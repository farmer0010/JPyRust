package com.jpyrust;

import com.jpyrust.internal.NativeLoader;
import com.jpyrust.internal.TorchBuilds;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;

final class PythonProvisioner {

    static final String STANDALONE_RELEASE = "20261110";
    static final String SETUPTOOLS = "setuptools>=84.2.1";
    static final Map<String, String> STANDALONE_PYTHON = Map.of(
            "3.11", "3.11.18",
            "3.12", "3.12.16",
            "3.13", "3.13.18",
            "3.14", "3.14.10",
            "3.14t", "3.14.10");
    static final Map<String, String> STANDALONE_SHA256 = Map.ofEntries(
            Map.entry("3.11.18-aarch64-apple-darwin", "73f1ed14486aa278d331e95f7d6d452f5cfb69d90b418e26e62fd4846d53557d"),
            Map.entry("3.11.18-x86_64-apple-darwin", "9ff3ea8df9037e692939a3f2348f5fd760239ab8eb9d0d2d11d099457dda63a0"),
            Map.entry("3.11.18-aarch64-unknown-linux-gnu", "623a370be4489d8c35c7a274be02f3007a030618cda29025780beb416c6c8861"),
            Map.entry("3.11.18-x86_64-unknown-linux-gnu", "ac0b758b6ae4ba1cb87f7091eb6bb17c9a383a9bcdb5c18493cdd4f34e35ae8c"),
            Map.entry("3.11.18-x86_64-unknown-linux-musl", "fa15a84daa4927a9fbe8b9fcc7f574c58003816b90ff8216f66f5d72007bf9b4"),
            Map.entry("3.11.18-aarch64-unknown-linux-musl", "b5ea5fc21de3128965bc63a5f27601da666f87b3d07fbfc814222ae64521752b"),
            Map.entry("3.11.18-x86_64-pc-windows-msvc", "5ca7e23bbcc8933a75f4ae9c3a5e5d1ffae5fd143aec9a9d77cf5124cc6e0eef"),
            Map.entry("3.12.16-aarch64-apple-darwin", "e956e60bc9465d577ef8062059aa05cd3a2665b4b8678a2ed24e432368330b8f"),
            Map.entry("3.12.16-x86_64-apple-darwin", "83f2922437e6d546d0fcdb8c11f150a8e52787e8d9ea8651b1974e20908eb1bc"),
            Map.entry("3.12.16-aarch64-unknown-linux-gnu", "4792f81750282597fb2a3389fe18b945ed2ba6aad5e45ad406d122c58cb33081"),
            Map.entry("3.12.16-x86_64-unknown-linux-gnu", "c2f87d4b4e8db3abddb0f116c6ccfc503d0cbdbb9ee8faacddad1b679ec12e99"),
            Map.entry("3.12.16-x86_64-unknown-linux-musl", "4f38d67f42dd29535e49b0ccdd6bc25ac7748b2c4550de78d8879ea4076ee9b3"),
            Map.entry("3.12.16-aarch64-unknown-linux-musl", "d92d39867d6f16d81876b683c088373e2a965407c2011ad9979ffb4859a8bdcb"),
            Map.entry("3.12.16-x86_64-pc-windows-msvc", "e23fe5b16926de1d81661b1a97352e89fb167549c55a6825796ccd0f32ec7f1b"),
            Map.entry("3.13.18-aarch64-apple-darwin", "1afd3983237c2a10277345f235be730e9cb49a123e0574ed252dbf3a841a24e4"),
            Map.entry("3.13.18-x86_64-apple-darwin", "a46bcdeecd28ba253522b321dcb3806da1b0ff581479fc1d27e9613e3ac44764"),
            Map.entry("3.13.18-aarch64-unknown-linux-gnu", "d25a65036d5e149db902fa52ad65878d0c00e9301360ec197832f99063087e9e"),
            Map.entry("3.13.18-x86_64-unknown-linux-gnu", "50c774f6674740739f791c05a9177ed03e2fe02abebda9bca3512eb7309b37cc"),
            Map.entry("3.13.18-x86_64-unknown-linux-musl", "5c917c146e2ece56111666fde1299b65d6cbfba42fc6e795038c0cc763f82174"),
            Map.entry("3.13.18-aarch64-unknown-linux-musl", "cbda367ec9db42b7f9c2bd7c1418c7c640c5d39ecf1c22feebe2d1bee6efd0d9"),
            Map.entry("3.13.18-x86_64-pc-windows-msvc", "7e93813bd362c6413f30788b248590e2f169df2d17dcac81aafbcc7a6eeb542c"),
            Map.entry("3.14.10-aarch64-apple-darwin", "42031ed5f0d38777335252c8c77d64708c8010dd67c128246bdec25000672666"),
            Map.entry("3.14.10-x86_64-apple-darwin", "f6c82fcf867b4aaadd373ac97699ad95fbb9c96f9ecf9b25775943aa5458b87f"),
            Map.entry("3.14.10-aarch64-unknown-linux-gnu", "e59f83159984a55e719bb3805a0b2b5b281f645769222218084b78b92eedc07f"),
            Map.entry("3.14.10-x86_64-unknown-linux-gnu", "3fe0d7c0538eb5d190c34582992d26230532551355cbd789fabc6591621cfc07"),
            Map.entry("3.14.10-x86_64-unknown-linux-musl", "f62b3abda3feae720ace6a9180ef4ea761a62e60917247d6b622cf69caab239d"),
            Map.entry("3.14.10-aarch64-unknown-linux-musl", "04059957a8a5d4fb858f26191cc6d193428de6f914ebfbe0591aee0bd29ff13f"),
            Map.entry("3.14.10-x86_64-pc-windows-msvc", "b9bee0a6f590914a495a8305701951e543b4475bb620d11661b49052b990456b"),
            Map.entry("3.14.10-aarch64-apple-darwin-freethreaded", "6a34150373dc4ec334518badfc210bac0ce31aef1df216a87db4aadda397200a"),
            Map.entry("3.14.10-x86_64-apple-darwin-freethreaded", "5281317d85a3c5ea20f8252e2f4f3c1eac466f957e2ac81153b4a68ae65f6efb"),
            Map.entry("3.14.10-aarch64-unknown-linux-gnu-freethreaded", "259969745d1c37d1893033a1ae3478b62b1add8e1c22e811981dcfca1c859d8d"),
            Map.entry("3.14.10-x86_64-unknown-linux-gnu-freethreaded", "5cdd0e655393fa3ac2c361665fcc6bf518f075ac8d82dfa1d74c278a1aa59e7c"),
            Map.entry("3.14.10-x86_64-unknown-linux-musl-freethreaded", "d498c8254eaca66eef4a58d5a6e08aaa44b1ab3204a2ed5456ce826ab44ffe5e"),
            Map.entry("3.14.10-aarch64-unknown-linux-musl-freethreaded", "6265d1d81393968d6ef71e476f445f5c42064dc12bf969089cbfec3725f6aab8"),
            Map.entry("3.14.10-x86_64-pc-windows-msvc-freethreaded", "b133944c3c8ce5d78afea2d0e8e3f9653f6e70becd2e21defeacdbcd51f64e2c"));

    private static final Map<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

    private final Path requirementsFile;
    private final Path pythonInterpreter;
    private final String pythonVersion;
    private final String torchBuild;
    private final List<Path> moduleDirs;
    private final List<String> extras;
    private final String llmModel;
    private final String llmBackend;
    private final String embeddingModel;
    private final int threads;
    private final BiConsumer<String, String> logger;
    private String resolvedTorch = TorchBuilds.DEFAULT;
    private Path pythonExe;

    PythonProvisioner(Path requirementsFile, Path pythonInterpreter, String pythonVersion, String torchBuild,
            List<Path> moduleDirs, List<String> extras, String llmModel, String llmBackend, String embeddingModel, int threads,
            BiConsumer<String, String> logger) {
        this.requirementsFile = requirementsFile;
        this.pythonInterpreter = pythonInterpreter;
        this.pythonVersion = pythonVersion;
        this.torchBuild = torchBuild;
        this.moduleDirs = List.copyOf(moduleDirs);
        this.extras = List.copyOf(extras);
        this.llmModel = llmModel;
        this.llmBackend = llmBackend;
        this.embeddingModel = embeddingModel;
        this.threads = threads;
        this.logger = logger;
    }

    String resolvedTorch() {
        return resolvedTorch;
    }

    Path pythonExe() {
        return pythonExe;
    }

    private void log(String level, String msg) {
        logger.accept(level, msg);
    }

    void setupEmbeddedPython(Path targetDir) throws Exception {
        locked(targetDir, "setting up Python in " + targetDir, () -> {
            provision(targetDir);
            return null;
        });
    }

    <T> T locked(Path dir, String what, Callable<T> body) throws Exception {
        Files.createDirectories(dir);
        Path lockFile = dir.resolve(".lock").toAbsolutePath().normalize();
        ReentrantLock local = LOCKS.computeIfAbsent(lockFile, key -> new ReentrantLock());
        if (!local.tryLock()) {
            log("INFO", "Waiting for another bridge that is " + what);
            local.lock();
        }
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                log("INFO", "Waiting for another process that is " + what);
                lock = channel.lock();
            }
            try {
                return body.call();
            } finally {
                lock.release();
            }
        } finally {
            local.unlock();
        }
    }

    private void provision(Path targetDir) throws Exception {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        NativeLoader.extractFile("/ai_worker.py", targetDir.resolve("ai_worker.py"));
        NativeLoader.extractFile("/jpyrust.py", targetDir.resolve("jpyrust.py"));
        Path requirements = targetDir.resolve("requirements.txt");
        if (requirementsFile != null) {
            Files.copy(requirementsFile, requirements, StandardCopyOption.REPLACE_EXISTING);
        } else {
            NativeLoader.extractFile("/requirements.txt", requirements);
        }
        for (String extra : extras) {
            NativeLoader.extractFile("/extras/" + extra + ".py", targetDir.resolve("extras/" + extra + ".py"));
            Path extraRequirements = targetDir.resolve("extras/" + extra + ".txt");
            NativeLoader.extractFile("/extras/" + extra + ".txt", extraRequirements);
            Files.writeString(requirements, "\n" + Files.readString(extraRequirements), StandardOpenOption.APPEND);
        }
        if (extras.contains("llm") && llmBackend.equals("mlx")) {
            Path mlxRequirements = targetDir.resolve("extras/llm-mlx.txt");
            NativeLoader.extractFile("/extras/llm-mlx.txt", mlxRequirements);
            Files.writeString(requirements, "\n" + Files.readString(mlxRequirements), StandardOpenOption.APPEND);
        }
        writeWorkerConfig(targetDir.resolve("worker.json"));
        String requirementsHash = sha256Hex((SETUPTOOLS + "\n" + Files.readString(requirements)).getBytes(StandardCharsets.UTF_8));
        List<String> torchLines = TorchBuilds.torchRequirements(Files.readString(requirements));
        resolvedTorch = resolveTorch(torchLines);

        deleteRecursively(targetDir.resolve("python_dist"));
        setupVenvPython(targetDir, requirementsHash, isWindows, torchLines);
    }

    private String resolveTorch(List<String> torchLines) {
        if (torchBuild.equals(TorchBuilds.DEFAULT)) {
            return TorchBuilds.DEFAULT;
        }
        if (torchLines.isEmpty()) {
            log("INFO", "torch(\"" + torchBuild + "\") ignored: the requirements do not install torch");
            return TorchBuilds.DEFAULT;
        }
        boolean mac = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
        String build = torchBuild;
        if (build.equals(TorchBuilds.AUTO)) {
            build = TorchBuilds.recommend(mac, TorchBuilds.detectDriverCuda(), TorchBuilds.pinnedTorch(torchLines, pythonInterpreter == null ? pythonVersion : null),
                    TorchBuilds::published);
        } else if (mac && !build.equals(TorchBuilds.CPU)) {
            throw new IllegalStateException("torch(\"" + build + "\") has no macOS wheels; use default or cpu");
        }
        log("INFO", "Using torch build " + build);
        return build;
    }

    private void writeWorkerConfig(Path configFile) throws Exception {
        StringBuilder json = new StringBuilder("{\"extras\": [");
        for (int i = 0; i < extras.size(); i++) {
            if (i > 0) {
                json.append(", ");
            }
            json.append('"').append(extras.get(i)).append('"');
        }
        json.append("], \"module_dirs\": [");
        for (int i = 0; i < moduleDirs.size(); i++) {
            if (i > 0) {
                json.append(", ");
            }
            json.append('"').append(moduleDirs.get(i).toString().replace("\\", "\\\\").replace("\"", "\\\""))
                    .append('"');
        }
        json.append("], \"llm_model\": \"").append(llmModel.replace("\\", "\\\\").replace("\"", "\\\""))
                .append("\", \"llm_backend\": \"").append(llmBackend)
                .append("\", \"embedding_model\": \"")
                .append(embeddingModel.replace("\\", "\\\\").replace("\"", "\\\""))
                .append("\", \"threads\": ").append(threads).append("}\n");
        Files.writeString(configFile, json.toString());
    }

    private static boolean isInstalled(Path markerFile, String requirementsHash) throws Exception {
        return Files.exists(markerFile) && Files.readString(markerFile).trim().equals(requirementsHash);
    }

    private static String sha256Hex(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static Path cacheDir() {
        return Paths.get(System.getProperty("user.home"), ".jpyrust", "cache");
    }

    private boolean freeThreaded() {
        return pythonVersion.endsWith("t");
    }

    private Path standalonePython() throws Exception {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        boolean isWindows = os.contains("win");
        String arch = NativeLoader.normalizeArch(System.getProperty("os.arch"));
        String triple = arch + (isWindows ? "-pc-windows-msvc" : os.contains("mac") ? "-apple-darwin"
                : NativeLoader.isMusl() ? "-unknown-linux-musl" : "-unknown-linux-gnu");
        String version = STANDALONE_PYTHON.get(pythonVersion);
        String variant = freeThreaded() ? "-freethreaded" : "";
        String sha256 = STANDALONE_SHA256.get(version + "-" + triple + variant);
        if (sha256 == null) {
            throw new JPyRustException("No Python " + pythonVersion + " download for " + triple
                    + "; pass python(Path) to use an installed interpreter");
        }
        String name = "cpython-" + version + "+" + STANDALONE_RELEASE + "-" + triple + variant + "-install_only";
        Path home = cacheDir().resolve(name);
        Path python = home.resolve(isWindows ? "python/python.exe" : "python/bin/python3");
        if (Files.exists(python)) {
            return python;
        }
        return locked(cacheDir(), "downloading " + name, () -> {
            if (!Files.exists(python)) {
                installStandalone(name, sha256, home, python);
            }
            return python;
        });
    }

    private void installStandalone(String name, String sha256, Path home, Path python) throws Exception {
        Path archive = download(standaloneUrl(standaloneMirror(), name), sha256, cacheDir().resolve(name + ".tar.gz"));
        Path staging = Files.createTempDirectory(cacheDir(), "extract-");
        runOrFail("Failed to extract " + archive, cacheDir(), "tar", "-xzf", archive.toString(), "-C", staging.toString());
        try {
            Files.move(staging, home, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.FileSystemException e) {
            if (!Files.exists(python)) {
                throw e;
            }
            deleteRecursively(staging);
        }
        Files.deleteIfExists(archive);
    }

    static final String STANDALONE_BASE = "https://github.com/astral-sh/python-build-standalone/releases/download";

    static String standaloneMirror() {
        String mirror = System.getProperty("jpyrust.python-mirror");
        if (mirror == null || mirror.isBlank()) {
            mirror = System.getenv("JPYRUST_PYTHON_MIRROR");
        }
        return mirror == null || mirror.isBlank() ? STANDALONE_BASE : mirror.trim();
    }

    static String standaloneUrl(String base, String name) {
        String trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return trimmed + "/" + STANDALONE_RELEASE + "/" + name.replace("+", "%2B") + ".tar.gz";
    }

    private static void deleteRecursively(Path dir) throws Exception {
        if (!Files.exists(dir)) {
            return;
        }
        try (var paths = Files.walk(dir)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    private Path download(String url, String expectedSha256, Path target) throws Exception {
        Files.createDirectories(target.getParent());
        if (Files.exists(target) && sha256Hex(Files.readAllBytes(target)).equals(expectedSha256)) {
            return target;
        }
        log("INFO", "Downloading " + url);
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .proxy(ProxySelector.getDefault())
                .connectTimeout(Duration.ofSeconds(30))
                .build();
        HttpResponse<Path> response = client.send(HttpRequest.newBuilder(URI.create(url)).build(),
                HttpResponse.BodyHandlers.ofFile(target));
        if (response.statusCode() != 200) {
            Files.deleteIfExists(target);
            throw new RuntimeException("Download failed (HTTP " + response.statusCode() + "): " + url);
        }
        String actual = sha256Hex(Files.readAllBytes(target));
        if (!actual.equals(expectedSha256)) {
            Files.deleteIfExists(target);
            throw new RuntimeException("Checksum mismatch for " + url + ": expected " + expectedSha256 + ", got " + actual);
        }
        return target;
    }

    void runOrFail(String failureMessage, Path workingDir, String... command) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workingDir.toFile());
        pb.redirectErrorStream(true);
        Process process = pb.start();
        ArrayDeque<String> tail = drainQuietly(process);
        if (process.waitFor() != 0) {
            throw new RuntimeException(tail.isEmpty() ? failureMessage
                    : failureMessage + "\nLast output:\n" + String.join("\n", tail));
        }
    }

    private void setupVenvPython(Path targetDir, String requirementsHash, boolean isWindows, List<String> torchLines)
            throws Exception {
        Path markerFile = targetDir.resolve(".installed");
        Path venvDir = targetDir.resolve("venv");
        Path venvPython = venvDir.resolve(isWindows ? "Scripts/python.exe" : "bin/python3");
        Path requirements = targetDir.resolve("requirements.txt");

        Path interpreterFile = venvDir.resolve(".jpyrust-python");
        String interpreter = pythonInterpreter != null
                ? "path:" + pythonInterpreter.toAbsolutePath()
                : "cpython-" + STANDALONE_PYTHON.get(pythonVersion) + "+" + STANDALONE_RELEASE
                        + (freeThreaded() ? "-freethreaded" : "");
        if (!resolvedTorch.equals(TorchBuilds.DEFAULT)) {
            interpreter += " torch=" + resolvedTorch;
        }
        if (Files.exists(markerFile) && Files.exists(venvPython) && !Files.exists(interpreterFile)) {
            Files.writeString(interpreterFile, interpreter);
        }
        if (Files.exists(markerFile)
                && !(Files.exists(interpreterFile) && Files.readString(interpreterFile).equals(interpreter))) {
            log("INFO", "Python changed to " + interpreter + "; rebuilding " + venvDir);
            deleteRecursively(venvDir);
            Files.delete(markerFile);
        }

        if (!Files.exists(markerFile)) {
            deleteRecursively(venvDir);
            log("INFO", "Creating Python venv at " + venvDir);
            if (pythonInterpreter != null) {
                runOrFail("Failed to create venv with " + pythonInterpreter + " at: " + venvDir, targetDir,
                        pythonInterpreter.toString(), "-m", "venv", "--system-site-packages", venvDir.toString());
            } else {
                runOrFail("Failed to create Python " + pythonVersion + " venv at: " + venvDir, targetDir,
                        standalonePython().toString(), "-m", "venv", venvDir.toString());
            }
            Files.writeString(interpreterFile, interpreter);
        }

        if (!isInstalled(markerFile, requirementsHash)) {
            log("INFO", "Installing Python packages into " + venvDir + "; the first run can take several minutes");
            runOrFail("Failed to update setuptools in " + venvDir, targetDir,
                    venvPython.toString(), "-m", "pip", "install", SETUPTOOLS);
            if (!resolvedTorch.equals(TorchBuilds.DEFAULT)) {
                List<String> command = new ArrayList<>(List.of(venvPython.toString(), "-m", "pip", "install",
                        "--index-url", TorchBuilds.INDEX + resolvedTorch));
                command.addAll(torchLines);
                runOrFail("pip install failed for the " + resolvedTorch + " build of torch in " + venvDir, targetDir,
                        command.toArray(String[]::new));
            }
            runOrFail("pip install failed for requirements.txt in " + venvDir, targetDir,
                    venvPython.toString(), "-m", "pip", "install", "-r", requirements.toString());

            Files.writeString(markerFile, requirementsHash);
            log("INFO", "Python packages installed in " + venvDir);
        }

        this.pythonExe = venvPython;
    }

    static final int OUTPUT_TAIL_LINES = 20;

    private ArrayDeque<String> drainQuietly(Process process) throws Exception {
        ArrayDeque<String> tail = new ArrayDeque<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                log(line.startsWith("Collecting ") ? "INFO" : "DEBUG", line);
                if (tail.size() == OUTPUT_TAIL_LINES) {
                    tail.removeFirst();
                }
                tail.addLast(line);
            }
        }
        return tail;
    }
}
