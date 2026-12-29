package com.jpyrust;

import com.jpyrust.internal.NativeLoader;
import com.jpyrust.internal.TorchBuilds;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.ref.Cleaner;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Runs Python tasks in worker processes and exchanges their data through shared memory.
 *
 * <p>Configure the bridge, call {@link #initialize()} once, then call tasks from any thread; {@link #close()} stops the
 * workers. The configuration methods return the bridge for chaining and throw {@link IllegalStateException} after
 * {@code initialize()}. The first {@code initialize()} downloads CPython and installs the requirements into
 * {@code ~/.jpyrust/<instanceId>}; later starts reuse them.
 *
 * <pre>{@code
 * try (JPyRustBridge bridge = new JPyRustBridge("demo").moduleDir(Path.of("python")).workers(2)) {
 *     bridge.initialize();
 *     String reply = bridge.call("ECHO", "hello");
 * }
 * }</pre>
 *
 * <p>Calls fail with {@link TaskFailedException} when the task raises, {@link WorkerCrashedException} when the worker
 * process dies, {@link WorkerTimeoutException} when a call runs past its timeout and {@link WorkerBusyException} when
 * {@link #queueTimeout(Duration)} passes. All of them extend {@link JPyRustException}. Settings can also come from
 * {@code jpyrust.*} system properties and {@code JPYRUST_*} environment variables, which {@code initialize()} applies on
 * top of the calls made here.
 */
public class JPyRustBridge implements AutoCloseable, TaskCalls {

    private static final String DEFAULT_PYTHON_VERSION = "3.12";
    private static final List<String> AVAILABLE_EXTRAS = List.of("vision", "audio", "ml", "llm", "embedding");
    private static final System.Logger LOGGER = System.getLogger("com.jpyrust");
    static final Cleaner CLEANER = Cleaner.create();

    static {
        try {
            NativeLoader.load("jpyrust");
        } catch (Throwable e) {
            throw new RuntimeException("Fatal: " + e.getMessage(), e);
        }
    }

    private final String instanceId;
    private long nativePtr = 0;
    private boolean initialized = false;
    private String workDir;
    private Path pythonExe;
    private Path requirementsFile;
    private Path pythonInterpreter;
    private String pythonVersion = DEFAULT_PYTHON_VERSION;
    private String torchBuild = TorchBuilds.DEFAULT;
    private String resolvedTorch = TorchBuilds.DEFAULT;
    private List<String> devices = List.of();
    private final List<Path> moduleDirs = new ArrayList<>();
    private final List<String> extras = new ArrayList<>();
    private String modelPath = "yolov8n.pt";
    private float confidence = 0.5f;
    private String whisperModelPath = "";
    private String llmModel = "";
    private String llmBackend = "transformers";
    private String embeddingModel = "";
    private Duration startupTimeout = Duration.ofSeconds(600);
    private Duration taskTimeout = Duration.ofSeconds(300);
    private Duration queueTimeout;
    private final AtomicInteger waitingCalls = new AtomicInteger();
    private final AtomicLong workerFailures = new AtomicLong();
    private int workerCount = 1;
    private int threadCount = 1;
    private Duration spinWait = Duration.ZERO;
    private String remoteAddress;
    private String remoteToken;
    private boolean remoteCompression;
    private RemoteWorkers remote;
    private final List<JPyRustBridge> extraWorkers = new ArrayList<>();
    private BlockingQueue<JPyRustBridge> idleWorkers;
    private ExecutorService asyncExecutor;
    private Resources resources;
    private Cleaner.Cleanable cleanable;
    private final ReentrantReadWriteLock lifecycleLock = new ReentrantReadWriteLock();

    /**
     * Creates a bridge. Nothing starts until {@link #initialize()}.
     *
     * @param instanceId names the work directory {@code ~/.jpyrust/<instanceId>}; bridges with different ids have separate
     *        environments, bridges with the same id share one
     */
    public JPyRustBridge(String instanceId) {
        this.instanceId = instanceId;
    }

    /**
     * The pip requirements of the worker environment, instead of the bundled ones ({@code numpy}). A change re-runs
     * {@code pip install} on the next {@code initialize()}.
     *
     * @param file a {@code requirements.txt}
     * @return this bridge
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge requirements(Path file) {
        requireNotInitialized("requirements");
        this.requirementsFile = file;
        return this;
    }

    /**
     * Imports every {@code *.py} file in {@code dir} when a worker starts, so their {@code @task} functions can be called.
     * Can be called more than once.
     *
     * @param dir a directory of Python modules
     * @return this bridge
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge moduleDir(Path dir) {
        requireNotInitialized("moduleDir");
        moduleDirs.add(dir.toAbsolutePath().normalize());
        return this;
    }

    /**
     * Builds the environment from an existing interpreter, with {@code --system-site-packages}, instead of downloading
     * CPython. Overrides {@link #pythonVersion(String)}.
     *
     * @param interpreter the {@code python} executable
     * @return this bridge
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge python(Path interpreter) {
        requireNotInitialized("python");
        this.pythonInterpreter = interpreter;
        return this;
    }

    /**
     * The CPython version to download. Default {@code "3.12"}. A change rebuilds the environment on the next
     * {@code initialize()}.
     *
     * @param version {@code "3.11"}, {@code "3.12"}, {@code "3.13"}, {@code "3.14"} or {@code "3.14t"} (free-threaded)
     * @return this bridge
     * @throws IllegalArgumentException for any other version
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge pythonVersion(String version) {
        requireNotInitialized("pythonVersion");
        if (!PythonProvisioner.STANDALONE_PYTHON.containsKey(version)) {
            throw new IllegalArgumentException("Unsupported Python version: " + version
                    + " (supported: " + PythonProvisioner.STANDALONE_PYTHON.keySet().stream().sorted().toList() + ")");
        }
        this.pythonVersion = version;
        return this;
    }

    /**
     * Adds built-in task bundles and their requirements: {@code vision} ({@code YOLO}, {@code EDGE_DETECT}), {@code audio}
     * ({@code WHISPER}), {@code ml} ({@code NLP_TEXTBLOB}, {@code REGRESSION}), {@code llm} ({@code LLM}) and {@code embedding}
     * ({@code EMBED}).
     *
     * @param names the extras
     * @return this bridge
     * @throws IllegalArgumentException for an unknown extra
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge extras(String... names) {
        requireNotInitialized("extras");
        for (String name : names) {
            if (!AVAILABLE_EXTRAS.contains(name)) {
                throw new IllegalArgumentException("Unknown extra: " + name + " (available: " + AVAILABLE_EXTRAS + ")");
            }
            if (!extras.contains(name)) {
                extras.add(name);
            }
        }
        return this;
    }

    /**
     * The YOLO model and confidence threshold of the {@code vision} extra. Default {@code yolov8n.pt} and 0.5.
     *
     * @param path a model name or file, resolved in the work directory
     * @param confidence detections below it are dropped
     * @return this bridge
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge model(String path, float confidence) {
        requireNotInitialized("model");
        this.modelPath = path;
        this.confidence = confidence;
        return this;
    }

    /**
     * The Whisper model of the {@code audio} extra.
     *
     * @param path a model name such as {@code "tiny"} or a checkpoint file
     * @return this bridge
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge whisperModel(String path) {
        requireNotInitialized("whisperModel");
        this.whisperModelPath = path;
        return this;
    }

    /**
     * The model of the {@code llm} extra. Each worker loads it at startup.
     *
     * @param nameOrPath a Hugging Face model id or a local directory
     * @return this bridge
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge llmModel(String nameOrPath) {
        requireNotInitialized("llmModel");
        this.llmModel = nameOrPath;
        return this;
    }

    /**
     * The model of the {@code embedding} extra. Each worker loads it at startup.
     *
     * @param nameOrPath a Hugging Face model id or a local directory
     * @return this bridge
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge embeddingModel(String nameOrPath) {
        requireNotInitialized("embeddingModel");
        this.embeddingModel = nameOrPath;
        return this;
    }

    /**
     * How the {@code llm} extra runs the model: {@code "transformers"} (default; PyTorch on CUDA, MPS or CPU) or
     * {@code "mlx"} (Apple's mlx-lm, Apple Silicon only).
     *
     * @param backend {@code "transformers"} or {@code "mlx"}
     * @return this bridge
     * @throws IllegalArgumentException for any other backend
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge llmBackend(String backend) {
        requireNotInitialized("llmBackend");
        if (!backend.equals("transformers") && !backend.equals("mlx")) {
            throw new IllegalArgumentException("llmBackend must be \"transformers\" or \"mlx\", not \"" + backend + "\"");
        }
        this.llmBackend = backend;
        return this;
    }

    /**
     * How long a worker may take to start and a call may take to run. Default 600 s and 300 s. A call past its timeout
     * kills the worker and throws {@link WorkerTimeoutException}.
     *
     * @param startup interpreter start and module import, which includes loading models
     * @param task one call
     * @return this bridge
     * @throws IllegalArgumentException if either is not positive
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge timeouts(Duration startup, Duration task) {
        requireNotInitialized("timeouts");
        if (startup.isNegative() || startup.isZero() || task.isNegative() || task.isZero()) {
            throw new IllegalArgumentException("Timeouts must be positive");
        }
        this.startupTimeout = startup;
        this.taskTimeout = task;
        return this;
    }

    /**
     * How long a call waits for a free worker when all are busy. Past it the call throws {@link WorkerBusyException}.
     * By default calls wait as long as it takes.
     *
     * @param timeout a positive wait
     * @return this bridge
     * @throws IllegalArgumentException if it is not positive
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge queueTimeout(Duration timeout) {
        requireNotInitialized("queueTimeout");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("queueTimeout must be positive");
        }
        this.queueTimeout = timeout;
        return this;
    }

    /**
     * A snapshot of the worker pool. It does not wait for or occupy a worker, so a health check or metrics gauge can call it
     * often.
     *
     * @return the slots, idle slots, waiting calls and failures so far
     */
    public WorkerStats workerStats() {
        lifecycleLock.readLock().lock();
        try {
            int slots = initialized && idleWorkers != null ? laneCount() : 0;
            int idle = initialized && idleWorkers != null ? idleWorkers.size() : 0;
            return new WorkerStats(slots, idle, waitingCalls.get(), workerFailures.get());
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    /**
     * Sends the built-in {@code STATUS} task if a worker is free, without waiting for one. On a remote bridge it always
     * asks the agent.
     *
     * @return the worker's status JSON, or empty if every worker is busy
     * @throws IllegalStateException if the bridge is not initialized
     */
    public Optional<String> statusIfIdle() {
        if (remoteAddress != null) {
            return Optional.of(untracedText("STATUS", "NONE"));
        }
        lifecycleLock.readLock().lock();
        try {
            if (!initialized) {
                throw new IllegalStateException("JPyRustBridge is not initialized or already closed");
            }
            JPyRustBridge worker = idleWorkers.poll();
            if (worker == null) {
                return Optional.empty();
            }
            try {
                byte[] reply = PlatformThreads.call(() -> worker.executeTask(workDir, "STATUS", java.util.UUID.randomUUID().toString(),
                        "NONE", new byte[0]));
                return Optional.of(new String(reply, java.nio.charset.StandardCharsets.UTF_8));
            } catch (RuntimeException e) {
                countFailure(e);
                throw e;
            } finally {
                idleWorkers.add(worker);
            }
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    private JPyRustBridge borrowWorker() throws InterruptedException {
        waitingCalls.incrementAndGet();
        try {
            if (queueTimeout == null) {
                return idleWorkers.take();
            }
            JPyRustBridge worker = idleWorkers.poll(queueTimeout.toNanos(), TimeUnit.NANOSECONDS);
            if (worker == null) {
                throw new WorkerBusyException("No Python worker became free within " + queueTimeout
                        + "; all " + laneCount() + " are busy");
            }
            return worker;
        } finally {
            waitingCalls.decrementAndGet();
        }
    }

    private void countFailure(RuntimeException e) {
        if (e instanceof WorkerCrashedException || e instanceof WorkerTimeoutException) {
            workerFailures.incrementAndGet();
        }
    }

    /**
     * How long the caller, the bridge and the worker keep checking for the next message before they sleep. Default 0 (off).
     * It makes small back-to-back calls faster at the cost of CPU time. Linux and macOS only, and only with {@code threads(1)}.
     *
     * @param window 0 to 10 ms
     * @return this bridge
     * @throws IllegalArgumentException outside that range
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge spinWait(Duration window) {
        requireNotInitialized("spinWait");
        if (window.isNegative() || window.compareTo(Duration.ofMillis(10)) > 0) {
            throw new IllegalArgumentException("spinWait must be between 0 and 10 ms");
        }
        this.spinWait = window;
        return this;
    }

    /**
     * Runs calls on the workers of a {@link RemoteAgent} on another machine instead of starting Python here
     * (experimental). The connection has no TLS; reach the agent through an SSH tunnel.
     *
     * @param hostAndPort the agent's address, such as {@code "localhost:7000"}
     * @param token the agent's token
     * @return this bridge
     * @throws IllegalArgumentException if the address has no port or the token is empty
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge remote(String hostAndPort, String token) {
        requireNotInitialized("remote");
        int colon = hostAndPort.lastIndexOf(':');
        if (colon <= 0 || !hostAndPort.substring(colon + 1).matches("\\d{1,5}")) {
            throw new IllegalArgumentException("remote needs host:port, got " + hostAndPort);
        }
        if (token == null || token.isEmpty()) {
            throw new IllegalArgumentException("remote needs the agent's token");
        }
        this.remoteAddress = hostAndPort;
        this.remoteToken = token;
        return this;
    }

    /**
     * Compresses the data of {@link #remote(String, String)} calls in both directions, skipping data that does not shrink.
     * Default off. Worth it on slow links with text, JSON or images.
     *
     * @param enabled whether to compress
     * @return this bridge
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge remoteCompression(boolean enabled) {
        requireNotInitialized("remoteCompression");
        this.remoteCompression = enabled;
        return this;
    }

    /**
     * The number of Python worker processes. Default 1. Calls from different threads run in parallel, one per process.
     * Replaces {@link #devices(String...)}.
     *
     * @param count at least 1
     * @return this bridge
     * @throws IllegalArgumentException if it is less than 1
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge workers(int count) {
        requireNotInitialized("workers");
        if (count < 1) {
            throw new IllegalArgumentException("workers must be at least 1");
        }
        this.workerCount = count;
        this.devices = List.of();
        return this;
    }

    /**
     * How many calls each worker process runs at once, on Python threads that share its modules and models. Default 1.
     * C extensions that release the GIL run in parallel; pure Python does too on {@code "3.14t"}.
     *
     * @param count at least 1
     * @return this bridge
     * @throws IllegalArgumentException if it is less than 1
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge threads(int count) {
        requireNotInitialized("threads");
        if (count < 1) {
            throw new IllegalArgumentException("threads must be at least 1");
        }
        this.threadCount = count;
        return this;
    }

    /**
     * Starts one worker per entry, each pinned to a device: {@code "cuda:N"} shows only GPU N to that worker (as
     * {@code cuda:0}), {@code "mps"} uses the Apple Silicon GPU and {@code "cpu"} hides every GPU. Replaces
     * {@link #workers(int)}.
     *
     * @param devices {@code "cuda:N"}, {@code "mps"} or {@code "cpu"}, one per worker
     * @return this bridge
     * @throws IllegalArgumentException if none is given or one is unknown
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge devices(String... devices) {
        requireNotInitialized("devices");
        if (devices.length == 0) {
            throw new IllegalArgumentException("devices needs at least one device");
        }
        List<String> checked = new ArrayList<>();
        for (String device : devices) {
            String normalized = device.trim().toLowerCase(Locale.ROOT);
            if (!normalized.matches("cpu|mps|cuda:\\d+")) {
                throw new IllegalArgumentException("Unknown device: " + device + " (use cuda:0, cuda:1, ..., mps or cpu)");
            }
            checked.add(normalized);
        }
        this.devices = List.copyOf(checked);
        this.workerCount = checked.size();
        return this;
    }

    /**
     * Which torch build pip installs when the requirements include {@code torch}. Default {@code "default"} (PyPI).
     * A change rebuilds the environment.
     *
     * @param build {@code "default"}, {@code "cpu"}, a CUDA build such as {@code "cu121"}, a ROCm build such as
     *        {@code "rocm6.2"}, or {@code "auto"} to pick from the installed NVIDIA driver
     * @return this bridge
     * @throws IllegalArgumentException for an unknown build
     * @throws IllegalStateException if called after {@code initialize()}
     */
    public synchronized JPyRustBridge torch(String build) {
        requireNotInitialized("torch");
        this.torchBuild = TorchBuilds.validate(build);
        return this;
    }

    /**
     * The devices set with {@link #devices(String...)}.
     *
     * @return the devices, empty when none were set
     */
    public synchronized List<String> devices() {
        return devices;
    }

    /**
     * The torch build: the one requested before {@code initialize()}, the one installed after it ({@code "auto"} resolved).
     *
     * @return the build name
     */
    public synchronized String torchBuild() {
        return initialized ? resolvedTorch : torchBuild;
    }

    private void applyOverrides() {
        override("jpyrust.python-version", "JPYRUST_PYTHON_VERSION").ifPresent(this::pythonVersion);
        override("jpyrust.torch", "JPYRUST_TORCH").ifPresent(this::torch);
        override("jpyrust.devices", "JPYRUST_DEVICES")
                .ifPresent(value -> devices(Arrays.stream(value.split(",")).map(String::trim)
                        .filter(device -> !device.isEmpty()).toArray(String[]::new)));
        override("jpyrust.workers", "JPYRUST_WORKERS").ifPresent(value -> workers(Integer.parseInt(value.trim())));
        override("jpyrust.llm-backend", "JPYRUST_LLM_BACKEND").ifPresent(this::llmBackend);
        override("jpyrust.threads", "JPYRUST_THREADS").ifPresent(value -> threads(Integer.parseInt(value.trim())));
        Optional<String> remoteOverride = override("jpyrust.remote", "JPYRUST_REMOTE");
        if (remoteOverride.isPresent()) {
            remote(remoteOverride.get().trim(), override("jpyrust.remote-token", "JPYRUST_REMOTE_TOKEN").orElse(remoteToken));
        }
        override("jpyrust.remote-compression", "JPYRUST_REMOTE_COMPRESSION")
                .ifPresent(value -> remoteCompression(Boolean.parseBoolean(value.trim())));
        override("jpyrust.spin-wait-micros", "JPYRUST_SPIN_WAIT_MICROS")
                .ifPresent(value -> spinWait(Duration.ofNanos(Long.parseLong(value.trim()) * 1000)));
    }

    private static boolean isAppleSilicon() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        String arch = System.getProperty("os.arch", "");
        return os.contains("mac") && (arch.equals("aarch64") || arch.equals("arm64"));
    }

    private static Optional<String> override(String property, String environment) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            value = System.getenv(environment);
        }
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(value.trim());
    }

    private void requireNotInitialized(String method) {
        if (initialized) {
            throw new IllegalStateException(method + "() must be called before initialize()");
        }
    }

    private static String newMemoryKey() {
        return "JR" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    /**
     * Starts the workers in {@code ~/.jpyrust/<instanceId>}. The first start downloads CPython and installs the
     * requirements; later starts reuse them. Calling it again does nothing.
     *
     * @throws JPyRustException if the environment cannot be set up or a worker fails to start
     */
    public synchronized void initialize() {
        String userHome = System.getProperty("user.home");
        Path defaultWorkDir = Paths.get(userHome, ".jpyrust", instanceId);
        initialize(defaultWorkDir.toString());
    }

    /**
     * Starts the workers in {@code workDirectory} instead of {@code ~/.jpyrust/<instanceId>}.
     *
     * @param workDirectory where the environment and the workers' files go
     * @throws JPyRustException if the environment cannot be set up or a worker fails to start
     */
    public synchronized void initialize(String workDirectory) {
        initialize(workDirectory, modelPath, confidence);
    }

    /**
     * Starts the workers with a YOLO model.
     *
     * @param workDirectory where the environment and the workers' files go
     * @param modelPath the YOLO model
     * @param confidence the YOLO threshold
     * @deprecated Set the model with {@link #model(String, float)} and call {@link #initialize(String)}.
     */
    @Deprecated(since = "4.6.0", forRemoval = true)
    public synchronized void initialize(String workDirectory, String modelPath, float confidence) {
        initialize(workDirectory, modelPath, confidence, newMemoryKey());
    }

    /**
     * Starts the workers with a YOLO model and a shared-memory name.
     *
     * @param workDirectory where the environment and the workers' files go
     * @param modelPath the YOLO model
     * @param confidence the YOLO threshold
     * @param memoryKey the shared-memory name
     * @deprecated Set the model with {@link #model(String, float)} and call {@link #initialize(String)}; the shared-memory
     *             key is chosen automatically.
     */
    @Deprecated(since = "4.6.0", forRemoval = true)
    public synchronized void initialize(String workDirectory, String modelPath, float confidence, String memoryKey) {
        initialize(workDirectory, modelPath, confidence, memoryKey, whisperModelPath);
    }

    /**
     * Starts the workers with YOLO and Whisper models and a shared-memory name.
     *
     * @param workDirectory where the environment and the workers' files go
     * @param modelPath the YOLO model
     * @param confidence the YOLO threshold
     * @param memoryKey the shared-memory name
     * @param whisperModelPath the Whisper model
     * @deprecated Set the models with {@link #model(String, float)} and {@link #whisperModel(String)} and call
     *             {@link #initialize(String)}; the shared-memory key is chosen automatically.
     */
    @Deprecated(since = "4.6.0", forRemoval = true)
    public synchronized void initialize(String workDirectory, String modelPath, float confidence, String memoryKey,
            String whisperModelPath) {
        if (initialized) {
            return;
        }

        this.workDir = workDirectory;

        try {
            applyOverrides();
            if (remoteAddress != null) {
                lifecycleLock.writeLock().lock();
                try {
                    remote = RemoteWorkers.connect(remoteAddress, remoteToken, taskTimeout, remoteCompression);
                    initialized = true;
                } finally {
                    lifecycleLock.writeLock().unlock();
                }
                return;
            }
            Path workPath = Paths.get(workDir);
            if (!Files.exists(workPath)) {
                Files.createDirectories(workPath);
            }

            if (llmBackend.equals("mlx") && !isAppleSilicon()) {
                throw new IllegalStateException("llmBackend(\"mlx\") needs Apple Silicon (macOS on arm64)");
            }
            PythonProvisioner provisioner = new PythonProvisioner(requirementsFile, pythonInterpreter, pythonVersion,
                    torchBuild, moduleDirs, extras, llmModel, llmBackend, embeddingModel, threadCount, this::log);
            provisioner.setupEmbeddedPython(workPath);
            resolvedTorch = provisioner.resolvedTorch();
            pythonExe = provisioner.pythonExe();

            lifecycleLock.writeLock().lock();
            try {
                long startupMs = startupTimeout.toMillis();
                long taskMs = taskTimeout.toMillis();
                long spinMicros = threadCount == 1 ? spinWait.toNanos() / 1000 : 0;
                int lanes = laneCount();
                initNative(workDir, workDir, modelPath, confidence, memoryKey, whisperModelPath, startupMs, taskMs,
                        spinMicros, deviceOf(0), null);
                idleWorkers = new ArrayBlockingQueue<>(lanes);
                idleWorkers.add(this);
                for (int i = 1; i < lanes; i++) {
                    int worker = i / threadCount;
                    JPyRustBridge sameProcess = i % threadCount == 0 ? null : lane(worker * threadCount);
                    JPyRustBridge lane = new JPyRustBridge(instanceId);
                    lane.initNative(workDir, workDir, modelPath, confidence, newMemoryKey(), whisperModelPath,
                            startupMs, taskMs, spinMicros, deviceOf(worker), sameProcess);
                    extraWorkers.add(lane);
                    idleWorkers.add(lane);
                }
                initialized = true;
                long[] pointers = new long[lanes];
                for (int i = 0; i < lanes; i++) {
                    pointers[i] = lane(i).nativePtr;
                }
                resources = new Resources(instanceId, pointers);
                cleanable = CLEANER.register(this, resources);
            } catch (RuntimeException e) {
                closeWorkers();
                throw e;
            } finally {
                lifecycleLock.writeLock().unlock();
            }

        } catch (Exception e) {
            throw new JPyRustException("Failed to initialize JPyRustBridge", e);
        }
    }

    private int laneCount() {
        return workerCount * threadCount;
    }

    private JPyRustBridge lane(int index) {
        return index == 0 ? this : extraWorkers.get(index - 1);
    }

    private String deviceOf(int worker) {
        return devices.isEmpty() ? "" : devices.get(worker);
    }

    /**
     * Writes a line from the native library to the {@code com.jpyrust} logger.
     *
     * @param level {@code DEBUG}, {@code INFO}, {@code WARN} or {@code ERROR}
     * @param msg the line
     * @deprecated Called by the native library to forward its log lines; it will not be public in 5.0. Configure the
     *             {@code com.jpyrust} logger instead.
     */
    @Deprecated(since = "4.6.0", forRemoval = true)
    public void log(String level, String msg) {
        System.Logger.Level loggerLevel = switch (level) {
            case "DEBUG" -> System.Logger.Level.DEBUG;
            case "WARN" -> System.Logger.Level.WARNING;
            case "ERROR" -> System.Logger.Level.ERROR;
            default -> System.Logger.Level.INFO;
        };
        LOGGER.log(loggerLevel, "[" + instanceId + "] " + msg);
    }

    private native void initNative(String workDir, String sourceScriptDir, String modelPath, float confidence,
            String memoryKey, String whisperModelPath, long startupTimeoutMs, long taskTimeoutMs, long spinMicros,
            String device, JPyRustBridge sameProcessAs);

    private native void closeNative();

    private static native void closeNativePtr(long statePtr);

    private native byte[] executeTask(String workDir, String taskType, String requestId, String metadata,
            byte[] data);

    private native void streamStart(String taskType, String requestId, String metadata, byte[] data);

    private native byte[] streamNext();

    private native void streamCancel();

    private native long refCreate(String name, byte[] data);

    private native long refExecute(String taskType, String requestId, String metadata, long input);

    static native long refLength(long ref);

    static native byte[] refRead(long ref, long offset, int length);

    static native void refFree(long ref);

    byte[] invokeTask(String taskType, String requestId, String metadata, byte[] data) {
        requireCommandFields(taskType, metadata);
        if (remoteAddress != null) {
            lifecycleLock.readLock().lock();
            try {
                if (!initialized) {
                    throw new IllegalStateException("JPyRustBridge is not initialized or already closed");
                }
                return remote.call(taskType, metadata, data);
            } finally {
                lifecycleLock.readLock().unlock();
            }
        }
        return onIdleWorker(worker -> worker.executeTask(workDir, taskType, requestId, metadata, data));
    }

    private <T> T onIdleWorker(java.util.function.Function<JPyRustBridge, T> action) {
        lifecycleLock.readLock().lock();
        try {
            if (!initialized) {
                throw new IllegalStateException("JPyRustBridge is not initialized or already closed");
            }
            JPyRustBridge worker = borrowWorker();
            try {
                return PlatformThreads.call(() -> action.apply(worker));
            } catch (RuntimeException e) {
                countFailure(e);
                throw e;
            } finally {
                idleWorkers.add(worker);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new JPyRustException("Interrupted while waiting for a free Python worker", e);
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    public CompletableFuture<byte[]> callAsync(String taskName, byte[] input, String args) {
        ExecutorService executor;
        synchronized (this) {
            if (!initialized) {
                throw new IllegalStateException("JPyRustBridge is not initialized or already closed");
            }
            if (asyncExecutor == null) {
                String threadName = "jpyrust-" + instanceId + "-async";
                asyncExecutor = Executors.newFixedThreadPool(laneCount(), runnable -> {
                    Thread thread = new Thread(runnable, threadName);
                    thread.setDaemon(true);
                    return thread;
                });
                if (resources != null) {
                    resources.executor = asyncExecutor;
                }
            }
            executor = asyncExecutor;
        }
        return CompletableFuture.supplyAsync(Tracing.withCurrentContext(() -> call(taskName, input, args)), executor);
    }

    /**
     * Runs a task once per input, in parallel on the free workers, and waits for all of them. On a remote bridge the calls
     * go in one round trip.
     *
     * @param taskName the task name, case-insensitive
     * @param inputs one input per call
     * @param args a single line of text every call receives
     * @return the results, in the order of the inputs
     * @throws JPyRustException the failure of the first input that failed, after all have finished
     */
    public List<byte[]> callAll(String taskName, List<byte[]> inputs, String args) {
        requireSingleLine(args);
        requireCommandFields(taskName, args);
        if (remoteAddress == null) {
            List<CompletableFuture<byte[]>> calls = inputs.stream().map(input -> callAsync(taskName, input, args)).toList();
            List<Object> outcomes = new ArrayList<>();
            for (CompletableFuture<byte[]> call : calls) {
                try {
                    outcomes.add(call.join());
                } catch (java.util.concurrent.CompletionException e) {
                    outcomes.add(e.getCause() instanceof RuntimeException failure ? failure : e);
                }
            }
            return firstFailureOrResults(outcomes);
        }
        Tracing.Span span = Tracing.start(taskName);
        lifecycleLock.readLock().lock();
        try {
            if (!initialized) {
                throw new IllegalStateException("JPyRustBridge is not initialized or already closed");
            }
            List<byte[]> results = firstFailureOrResults(remote.callAll(taskName, Tracing.args(args, span), inputs));
            span.end(null);
            return results;
        } catch (RuntimeException e) {
            span.end(e);
            throw e;
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    static List<byte[]> firstFailureOrResults(List<Object> outcomes) {
        List<byte[]> results = new ArrayList<>(outcomes.size());
        for (int i = 0; i < outcomes.size(); i++) {
            Object outcome = outcomes.get(i);
            if (outcome instanceof RuntimeException failure) {
                throw RemoteProtocol.exceptionOf(RemoteProtocol.kindOf(failure), "item " + i + ": " + failure.getMessage());
            }
            results.add((byte[]) outcome);
        }
        return results;
    }

    /**
     * Runs a task with no input.
     *
     * @param taskType the task name
     * @param metadata the args
     * @return the result decoded as UTF-8
     * @deprecated Use {@code new String(call(task, new byte[0], metadata), UTF_8)}, or {@link #statusIfIdle()} for
     *             {@code STATUS}.
     */
    @Deprecated(since = "4.6.0", forRemoval = true)
    public String sendTask(String taskType, String metadata) {
        return untracedText(taskType, metadata);
    }

    private String untracedText(String taskType, String metadata) {
        String requestId = java.util.UUID.randomUUID().toString();
        byte[] result = invokeTask(taskType, requestId, metadata, new byte[0]);
        return new String(result, java.nio.charset.StandardCharsets.UTF_8);
    }

    public byte[] call(String taskName, byte[] input, String args) {
        requireSingleLine(args);
        String requestId = java.util.UUID.randomUUID().toString();
        Tracing.Span span = Tracing.start(taskName);
        try {
            byte[] result = invokeTask(taskName, requestId, Tracing.args(args, span), input);
            span.end(null);
            return result;
        } catch (RuntimeException e) {
            span.end(e);
            throw e;
        }
    }

    static void requireCommandFields(String taskName, String metadata) {
        if (taskName == null || taskName.isEmpty() || taskName.codePoints().anyMatch(c -> c <= ' ' || Character.isWhitespace(c))) {
            throw new IllegalArgumentException("task name must be non-empty and contain no spaces or control characters: "
                    + taskName);
        }
        if (metadata != null && (metadata.contains("\n") || metadata.contains("\r"))) {
            throw new IllegalArgumentException("task metadata must not contain line breaks");
        }
    }

    private ArrayRef remoteCallRef(String taskName, ArrayRef input, String args) {
        Tracing.Span span = Tracing.start(taskName);
        lifecycleLock.readLock().lock();
        try {
            String metadata = Tracing.args(args, span);
            requireCommandFields(taskName, metadata);
            if (!initialized) {
                throw new IllegalStateException("JPyRustBridge is not initialized or already closed");
            }
            ArrayRef result = remote.callRef(taskName, metadata, input.remoteId(remote));
            span.end(null);
            return result;
        } catch (RuntimeException e) {
            span.end(e);
            throw e;
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    static void requireSingleLine(String args) {
        if (args.contains("\n") || args.contains("\r")) {
            throw new IllegalArgumentException("args must not contain line breaks");
        }
    }

    /**
     * Runs a task on UTF-8 text with empty {@code args}.
     *
     * @param taskName the task name, case-insensitive
     * @param input the text the task receives as {@code data} bytes
     * @return the task's result decoded as UTF-8
     * @see #call(String, byte[], String)
     */
    public String call(String taskName, String input) {
        byte[] result = call(taskName, input.getBytes(java.nio.charset.StandardCharsets.UTF_8), "");
        return new String(result, java.nio.charset.StandardCharsets.UTF_8);
    }

    public Stream<byte[]> callStream(String taskName, byte[] input, String args) {
        requireSingleLine(args);
        Tracing.Span span = Tracing.start(taskName);
        if (remoteAddress != null) {
            return remoteStream(taskName, input, args, span);
        }
        JPyRustBridge worker;
        try {
            worker = startStream(taskName, Tracing.args(args, span), input);
        } catch (RuntimeException e) {
            span.end(e);
            throw e;
        }
        ChunkIterator chunks = new ChunkIterator(worker, taskName, span);
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(chunks, Spliterator.ORDERED | Spliterator.NONNULL),
                false).onClose(chunks::cancel);
    }

    private Stream<byte[]> remoteStream(String taskName, byte[] input, String args, Tracing.Span span) {
        RemoteWorkers.Chunks chunks;
        lifecycleLock.readLock().lock();
        try {
            String metadata = Tracing.args(args, span);
            requireCommandFields(taskName, metadata);
            if (!initialized) {
                throw new IllegalStateException("JPyRustBridge is not initialized or already closed");
            }
            chunks = remote.stream(taskName, metadata, input, span::end);
        } catch (RuntimeException e) {
            span.end(e);
            throw e;
        } finally {
            lifecycleLock.readLock().unlock();
        }
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(chunks, Spliterator.ORDERED | Spliterator.NONNULL),
                false).onClose(chunks::cancel);
    }

    private JPyRustBridge startStream(String taskName, String args, byte[] input) {
        requireCommandFields(taskName, args);
        lifecycleLock.readLock().lock();
        try {
            if (!initialized) {
                throw new IllegalStateException("JPyRustBridge is not initialized or already closed");
            }
            JPyRustBridge worker = borrowWorker();
            try {
                PlatformThreads.call(() -> {
                    worker.streamStart(taskName, java.util.UUID.randomUUID().toString(), args, input);
                    return null;
                });
            } catch (RuntimeException e) {
                countFailure(e);
                idleWorkers.add(worker);
                throw e;
            }
            return worker;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new JPyRustException("Interrupted while waiting for a free Python worker", e);
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    /**
     * Runs a task that {@code yield}s, on UTF-8 text with empty {@code args}, and reads its values as text. Close the stream
     * to stop the task early.
     *
     * @param taskName the task name, case-insensitive
     * @param input the text the task receives as {@code data} bytes
     * @return the values the task yields, decoded as UTF-8
     * @see #callStream(String, byte[], String)
     */
    public Stream<String> callStream(String taskName, String input) {
        return callStream(taskName, input.getBytes(java.nio.charset.StandardCharsets.UTF_8), "")
                .map(chunk -> new String(chunk, java.nio.charset.StandardCharsets.UTF_8));
    }

    private final class ChunkIterator implements Iterator<byte[]> {

        // A lock rather than synchronized: on Java 21-23 a virtual thread blocked inside a monitor pins its carrier.
        private final ReentrantLock lock = new ReentrantLock();
        private final StreamState state;
        private final Cleaner.Cleanable cleanable;
        private byte[] pending;

        ChunkIterator(JPyRustBridge worker, String taskName, Tracing.Span span) {
            this.state = new StreamState(worker, taskName, span);
            this.cleanable = CLEANER.register(this, state);
        }

        @Override
        public boolean hasNext() {
            lock.lock();
            try {
                if (pending == null && !state.finished) {
                    pending = state.withWorker(state.worker::streamNext);
                    if (pending == null) {
                        state.finish();
                        cleanable.clean();
                    }
                }
                return pending != null;
            } finally {
                lock.unlock();
            }
        }

        @Override
        public byte[] next() {
            lock.lock();
            try {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                byte[] chunk = pending;
                pending = null;
                return chunk;
            } finally {
                lock.unlock();
            }
        }

        void cancel() {
            lock.lock();
            try {
                pending = null;
                state.cancel();
                cleanable.clean();
            } finally {
                lock.unlock();
            }
        }
    }

    private final class StreamState implements Runnable {

        private final JPyRustBridge worker;
        private final String taskName;
        private final Tracing.Span span;
        private final ReentrantLock lock = new ReentrantLock();
        private volatile boolean finished;

        StreamState(JPyRustBridge worker, String taskName, Tracing.Span span) {
            this.worker = worker;
            this.taskName = taskName;
            this.span = span;
        }

        @Override
        public void run() {
            lock.lock();
            try {
                if (!finished) {
                    log("WARN", "A stream of task " + taskName + " was not closed; cancelling it to free its worker. "
                            + "Close streams with try-with-resources.");
                    cancel();
                }
            } finally {
                lock.unlock();
            }
        }

        void cancel() {
            lock.lock();
            try {
                if (finished) {
                    return;
                }
                try {
                    withWorker(() -> {
                        worker.streamCancel();
                        return null;
                    });
                } catch (RuntimeException e) {
                    log("WARN", "Cancelling a stream failed: " + e.getMessage());
                }
                finish();
            } finally {
                lock.unlock();
            }
        }

        <T> T withWorker(java.util.function.Supplier<T> action) {
            lifecycleLock.readLock().lock();
            try {
                return PlatformThreads.call(action);
            } catch (RuntimeException e) {
                countFailure(e);
                finish(e);
                throw e;
            } finally {
                lifecycleLock.readLock().unlock();
            }
        }

        void finish() {
            finish(null);
        }

        void finish(Throwable error) {
            lock.lock();
            try {
                if (!finished) {
                    finished = true;
                    idleWorkers.add(worker);
                    span.end(error);
                }
            } finally {
                lock.unlock();
            }
        }
    }

    /**
     * Runs a task on an array, which the task receives as a {@code numpy.ndarray}.
     *
     * @param taskName the task name, case-insensitive
     * @param input the array
     * @param args a single line of text the task receives as {@code args}
     * @return the array the task returned
     * @throws JPyRustException if the task did not return an array
     */
    public NDArray call(String taskName, NDArray input, String args) {
        return toArray(taskName, call(taskName, input.npyBytes(), args));
    }

    /**
     * Copies an array into shared memory once, so several calls can use it without sending it again (experimental).
     *
     * @param input the array
     * @return a reference to the copy; close it to free the memory
     * @throws IllegalStateException if the bridge is not initialized
     */
    public ArrayRef put(NDArray input) {
        // macOS limits shared memory names to 31 characters.
        String name = "jpr_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 24);
        lifecycleLock.readLock().lock();
        try {
            if (!initialized) {
                throw new IllegalStateException("JPyRustBridge is not initialized or already closed");
            }
            if (remote != null) {
                return remote.put(input.npyBytes());
            }
            return ArrayRef.adopt(PlatformThreads.call(() -> refCreate(name, input.npyBytes())), "put");
        } finally {
            lifecycleLock.readLock().unlock();
        }
    }

    /**
     * Runs a task on a referenced array and leaves its result in shared memory (experimental).
     *
     * @param taskName the task name, case-insensitive
     * @param input an array from {@link #put(NDArray)} or an earlier {@code callRef} on this bridge
     * @param args a single line of text the task receives as {@code args}
     * @return a reference to the task's result; close it to free the memory
     * @throws JPyRustException if the task did not return an array
     */
    public ArrayRef callRef(String taskName, ArrayRef input, String args) {
        requireSingleLine(args);
        if (remoteAddress != null) {
            return remoteCallRef(taskName, input, args);
        }
        requireCommandFields(taskName, args);
        String requestId = java.util.UUID.randomUUID().toString();
        Tracing.Span span = Tracing.start(taskName);
        try {
            String metadata = Tracing.args(args, span);
            ArrayRef result = input.use(pointer -> ArrayRef.adopt(
                    onIdleWorker(worker -> worker.refExecute(taskName, requestId, metadata, pointer)), taskName));
            span.end(null);
            return result;
        } catch (RuntimeException e) {
            span.end(e);
            throw e;
        }
    }

    /**
     * Runs a task on an array without blocking the caller.
     *
     * @param taskName the task name, case-insensitive
     * @param input the array
     * @param args a single line of text the task receives as {@code args}
     * @return a future completed with the array the task returned
     */
    public CompletableFuture<NDArray> callAsync(String taskName, NDArray input, String args) {
        return callAsync(taskName, input.npyBytes(), args).thenApply(result -> toArray(taskName, result));
    }

    /**
     * Builds a typed interface over this bridge's tasks; see {@link TaskCalls#proxy(Class, TaskCalls)}.
     *
     * @param type the interface
     * @param <T> the interface
     * @return the proxy
     */
    public <T> T proxy(Class<T> type) {
        return TaskCalls.proxy(type, this);
    }

    /**
     * Starts building a {@link Batcher} that groups single-array calls into batches for {@code taskName}.
     *
     * @param taskName the task name, case-insensitive
     * @return the builder
     */
    public Batcher.Builder batcher(String taskName) {
        return new Batcher.Builder(this, taskName);
    }

    static NDArray toArray(String taskName, byte[] result) {
        if (!NDArray.isNpy(result)) {
            throw new JPyRustException("Task " + taskName + " returned " + result.length
                    + " bytes, not an array; return a numpy.ndarray");
        }
        return NDArray.fromNpy(result);
    }

    /** The first {@code length} bytes of {@code data}, from index 0 whatever its position. */
    private static byte[] bytes(ByteBuffer data, int length) {
        byte[] bytes = new byte[length];
        data.get(0, bytes);
        return bytes;
    }

    /**
     * Runs the {@code YOLO} task.
     *
     * @param data the encoded image, read from index 0
     * @param length how many bytes of {@code data}
     * @param width the image width
     * @param height the image height
     * @param channels the image channels
     * @return the detections as JSON bytes
     * @deprecated Use {@code call("YOLO", imageBytes, width + " " + height + " " + channels)}.
     */
    @Deprecated(since = "4.6.0", forRemoval = true)
    public byte[] processImage(ByteBuffer data, int length, int width, int height, int channels) {
        String requestId = java.util.UUID.randomUUID().toString();
        String metadata = width + " " + height + " " + channels;
        return invokeTask("YOLO", requestId, metadata, bytes(data, length));
    }

    /**
     * Runs the {@code YOLO} task with a request id.
     *
     * @param data the encoded image, read from index 0
     * @param length how many bytes of {@code data}
     * @param width the image width
     * @param height the image height
     * @param channels the image channels
     * @param requestId an id for the worker's logs
     * @return the detections as JSON bytes
     * @deprecated Use {@code call("YOLO", imageBytes, width + " " + height + " " + channels)}.
     */
    @Deprecated(since = "4.6.0", forRemoval = true)
    public byte[] processImage(ByteBuffer data, int length, int width, int height, int channels, String requestId) {
        String metadata = width + " " + height + " " + channels;
        return invokeTask("YOLO", requestId, metadata, bytes(data, length));
    }

    /**
     * Runs the {@code WHISPER} task.
     *
     * @param data the WAV bytes, read from index 0
     * @param length how many bytes of {@code data}
     * @param sampleRate the sample rate
     * @return the transcript as UTF-8 bytes
     * @deprecated Use {@code call("WHISPER", audioBytes, String.valueOf(sampleRate))}.
     */
    @Deprecated(since = "4.6.0", forRemoval = true)
    public byte[] processAudio(ByteBuffer data, int length, int sampleRate) {
        String requestId = java.util.UUID.randomUUID().toString();
        String metadata = String.valueOf(sampleRate);
        return invokeTask("WHISPER", requestId, metadata, bytes(data, length));
    }

    /**
     * Runs the {@code EDGE_DETECT} task.
     *
     * @param imageData the raw pixels
     * @param width the image width
     * @param height the image height
     * @param channels the image channels
     * @return the edges as JPEG bytes
     * @deprecated Use {@code call("EDGE_DETECT", pixels, width + " " + height + " " + channels)}.
     */
    @Deprecated(since = "4.6.0", forRemoval = true)
    public byte[] processEdgeDetection(byte[] imageData, int width, int height, int channels) {
        return call("EDGE_DETECT", imageData, width + " " + height + " " + channels);
    }

    /**
     * Runs the {@code NLP_TEXTBLOB} task.
     *
     * @param text the text
     * @return the sentiment
     * @deprecated Use {@code call("NLP_TEXTBLOB", text)}.
     */
    @Deprecated(since = "4.6.0", forRemoval = true)
    public String processNlp(String text) {
        return call("NLP_TEXTBLOB", text);
    }

    /**
     * Runs the {@code REGRESSION} task.
     *
     * @param jsonPoints {@code [x, y]} pairs as JSON
     * @return the slope and intercept
     * @deprecated Use {@code call("REGRESSION", jsonPoints)}.
     */
    @Deprecated(since = "4.6.0", forRemoval = true)
    public String processRegression(String jsonPoints) {
        return call("REGRESSION", jsonPoints);
    }

    /**
     * Runs {@code ai_worker.py} once in a new Python process on an image.
     *
     * @param data the image, read from index 0
     * @param length how many bytes of {@code data}
     * @param width the image width
     * @param height the image height
     * @param channels the image channels
     * @return the process output, or an error message
     * @deprecated Starts a new Python process for every call; use {@link #call(String, byte[], String)} with a running
     *             worker.
     */
    @Deprecated(since = "4.6.0", forRemoval = true)
    public String runPythonRaw(ByteBuffer data, int length, int width, int height, int channels) {
        String requestId = java.util.UUID.randomUUID().toString();
        String inputFilePath = workDir + "/input_" + requestId + ".dat";
        String outputFilePath = workDir + "/output_" + requestId + ".dat";
        Path scriptPath = Paths.get(workDir, "ai_worker.py");

        try {
            byte[] inputBuffer = new byte[length];
            data.position(0);
            data.get(inputBuffer);

            try (FileOutputStream fos = new FileOutputStream(inputFilePath)) {
                fos.write((length >> 24) & 0xFF);
                fos.write((length >> 16) & 0xFF);
                fos.write((length >> 8) & 0xFF);
                fos.write(length & 0xFF);
                fos.write(inputBuffer);
                fos.flush();
            }

            File outputFile = new File(outputFilePath);
            if (outputFile.exists()) {
                outputFile.delete();
            }

            ProcessBuilder pb = new ProcessBuilder(
                    pythonExe.toString(),
                    scriptPath.toString(),
                    "--daemon",
                    "--instance-id", instanceId);
            pb.redirectErrorStream(false);
            Process process = pb.start();

            String response;
            try (BufferedReader stdout = new BufferedReader(new InputStreamReader(process.getInputStream()));
                    java.io.OutputStream stdin = process.getOutputStream()) {

                String ready = stdout.readLine();
                if (ready == null || !ready.trim().equals("READY")) {
                    process.destroyForcibly();
                    return "Error: Python worker did not signal READY (got: " + ready + ")";
                }

                String command = "EXECUTE YOLO " + requestId + " " + width + " " + height + " " + channels + "\n";
                stdin.write(command.getBytes("UTF-8"));
                stdin.flush();

                response = stdout.readLine();

                stdin.write("EXIT\n".getBytes("UTF-8"));
                stdin.flush();
            }

            process.waitFor();

            if (response == null || !response.startsWith("DONE")) {
                return "Error: Python worker did not complete the task (got: " + response + ")";
            }

            if (!outputFile.exists()) {
                return "Error: Python did not create output file";
            }

            byte[] outputBuffer;
            try (FileInputStream fis = new FileInputStream(outputFilePath)) {
                int b1 = fis.read();
                int b2 = fis.read();
                int b3 = fis.read();
                int b4 = fis.read();
                int outputLength = (b1 << 24) | (b2 << 16) | (b3 << 8) | b4;

                outputBuffer = new byte[outputLength];
                int totalRead = 0;
                while (totalRead < outputLength) {
                    int read = fis.read(outputBuffer, totalRead, outputLength - totalRead);
                    if (read == -1)
                        break;
                    totalRead += read;
                }
            }

            data.position(0);
            data.put(outputBuffer);
            data.flip();

            return response;

        } catch (Exception e) {
            return "Error interacting with Python: " + e.getMessage();
        } finally {
            new File(inputFilePath).delete();
            new File(outputFilePath).delete();
        }
    }

    /**
     * Waits for calls that are running to return, then stops the workers and frees their shared memory. Closing twice,
     * or closing a bridge that was never initialized, does nothing.
     */
    public synchronized void close() {
        lifecycleLock.writeLock().lock();
        try {
            if (initialized && remote != null) {
                if (asyncExecutor != null) {
                    asyncExecutor.shutdownNow();
                    asyncExecutor = null;
                }
                remote.close();
                remote = null;
                initialized = false;
            } else if (initialized) {
                closeWorkers();
                initialized = false;
                resources.closed = true;
                cleanable.clean();
            }
        } finally {
            lifecycleLock.writeLock().unlock();
        }
    }

    private void closeWorkers() {
        if (asyncExecutor != null) {
            asyncExecutor.shutdownNow();
            asyncExecutor = null;
        }
        for (JPyRustBridge worker : extraWorkers) {
            worker.closeNative();
        }
        extraWorkers.clear();
        closeNative();
    }

    private static final class Resources implements Runnable {
        private final String instanceId;
        private final long[] pointers;
        private volatile ExecutorService executor;
        private volatile boolean closed;

        Resources(String instanceId, long[] pointers) {
            this.instanceId = instanceId;
            this.pointers = pointers;
        }

        @Override
        public void run() {
            if (closed) {
                return;
            }
            LOGGER.log(System.Logger.Level.WARNING, "[" + instanceId + "] JPyRustBridge was not closed; stopping its "
                    + pointers.length + " Python worker(s). Call close() or use try-with-resources.");
            if (executor != null) {
                executor.shutdownNow();
            }
            for (long pointer : pointers) {
                closeNativePtr(pointer);
            }
        }
    }
}
