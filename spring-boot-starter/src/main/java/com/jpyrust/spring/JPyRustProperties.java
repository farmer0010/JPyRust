package com.jpyrust.spring;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The {@code jpyrust.*} settings the auto-configured {@link com.jpyrust.JPyRustBridge} is built from. Each one maps to the
 * bridge method of the same name.
 */
@ConfigurationProperties("jpyrust")
public class JPyRustProperties {

    private String instanceId = "default";
    private String workDir;
    private Path requirements;
    private List<Path> moduleDirs = new ArrayList<>();
    private List<String> extras = new ArrayList<>();
    private Path python;
    private String pythonVersion = "3.12";
    private String torch = "default";
    private List<String> devices = new ArrayList<>();
    private int workers = 1;
    private int threads = 1;
    private Duration startupTimeout = Duration.ofSeconds(600);
    private Duration taskTimeout = Duration.ofSeconds(300);
    private Duration queueTimeout;
    private String model = "yolov8n.pt";
    private float confidence = 0.5f;
    private String whisperModel = "";
    private String llmModel = "";
    private String llmBackend = "transformers";
    private String embeddingModel = "";
    private Duration spinWait = Duration.ZERO;
    private String remote;
    private String remoteToken;
    private boolean remoteCompression;

    /**
     * {@code jpyrust.instance-id}: Names the bridge and its work directory {@code ~/.jpyrust/<instance-id>}. Default {@code default}.
     *
     * @return the value
     */
    public String getInstanceId() {
        return instanceId;
    }

    /**
     * Sets {@code jpyrust.instance-id}.
     *
     * @param instanceId the value; see {@link #getInstanceId()}
     */
    public void setInstanceId(String instanceId) {
        this.instanceId = instanceId;
    }

    /**
     * {@code jpyrust.work-dir}: The work directory, instead of {@code ~/.jpyrust/<instance-id>}. Pin it in containers that run as an arbitrary user.
     *
     * @return the value
     */
    public String getWorkDir() {
        return workDir;
    }

    /**
     * Sets {@code jpyrust.work-dir}.
     *
     * @param workDir the value; see {@link #getWorkDir()}
     */
    public void setWorkDir(String workDir) {
        this.workDir = workDir;
    }

    /**
     * {@code jpyrust.requirements}: A pip {@code requirements.txt} for the worker environment, instead of the bundled one. See {@link com.jpyrust.JPyRustBridge#requirements(Path)}.
     *
     * @return the value
     */
    public Path getRequirements() {
        return requirements;
    }

    /**
     * Sets {@code jpyrust.requirements}.
     *
     * @param requirements the value; see {@link #getRequirements()}
     */
    public void setRequirements(Path requirements) {
        this.requirements = requirements;
    }

    /**
     * {@code jpyrust.module-dirs}: Directories whose {@code *.py} files every worker imports. See {@link com.jpyrust.JPyRustBridge#moduleDir(Path)}.
     *
     * @return the value
     */
    public List<Path> getModuleDirs() {
        return moduleDirs;
    }

    /**
     * Sets {@code jpyrust.module-dirs}.
     *
     * @param moduleDirs the value; see {@link #getModuleDirs()}
     */
    public void setModuleDirs(List<Path> moduleDirs) {
        this.moduleDirs = moduleDirs;
    }

    /**
     * {@code jpyrust.extras}: Built-in task bundles: {@code vision}, {@code audio}, {@code ml}, {@code llm}, {@code embedding}. See {@link com.jpyrust.JPyRustBridge#extras(String...)}.
     *
     * @return the value
     */
    public List<String> getExtras() {
        return extras;
    }

    /**
     * Sets {@code jpyrust.extras}.
     *
     * @param extras the value; see {@link #getExtras()}
     */
    public void setExtras(List<String> extras) {
        this.extras = extras;
    }

    /**
     * {@code jpyrust.python}: An existing interpreter to build the environment from, instead of downloading CPython. See {@link com.jpyrust.JPyRustBridge#python(Path)}.
     *
     * @return the value
     */
    public Path getPython() {
        return python;
    }

    /**
     * Sets {@code jpyrust.python}.
     *
     * @param python the value; see {@link #getPython()}
     */
    public void setPython(Path python) {
        this.python = python;
    }

    /**
     * {@code jpyrust.python-version}: The CPython version to download. Default {@code 3.12}. See {@link com.jpyrust.JPyRustBridge#pythonVersion(String)}.
     *
     * @return the value
     */
    public String getPythonVersion() {
        return pythonVersion;
    }

    /**
     * Sets {@code jpyrust.python-version}.
     *
     * @param pythonVersion the value; see {@link #getPythonVersion()}
     */
    public void setPythonVersion(String pythonVersion) {
        this.pythonVersion = pythonVersion;
    }

    /**
     * {@code jpyrust.torch}: The torch build pip installs. Default {@code default}. See {@link com.jpyrust.JPyRustBridge#torch(String)}.
     *
     * @return the value
     */
    public String getTorch() {
        return torch;
    }

    /**
     * Sets {@code jpyrust.torch}.
     *
     * @param torch the value; see {@link #getTorch()}
     */
    public void setTorch(String torch) {
        this.torch = torch;
    }

    /**
     * {@code jpyrust.devices}: One worker per entry, pinned to {@code cuda:N}, {@code mps} or {@code cpu}; replaces {@code workers} when set. See {@link com.jpyrust.JPyRustBridge#devices(String...)}.
     *
     * @return the value
     */
    public List<String> getDevices() {
        return devices;
    }

    /**
     * Sets {@code jpyrust.devices}.
     *
     * @param devices the value; see {@link #getDevices()}
     */
    public void setDevices(List<String> devices) {
        this.devices = devices;
    }

    /**
     * {@code jpyrust.workers}: The number of Python worker processes. Default 1. See {@link com.jpyrust.JPyRustBridge#workers(int)}.
     *
     * @return the value
     */
    public int getWorkers() {
        return workers;
    }

    /**
     * Sets {@code jpyrust.workers}.
     *
     * @param workers the value; see {@link #getWorkers()}
     */
    public void setWorkers(int workers) {
        this.workers = workers;
    }

    /**
     * {@code jpyrust.startup-timeout}: How long a worker may take to start, including loading models. Default 600 s. See {@link com.jpyrust.JPyRustBridge#timeouts(Duration, Duration)}.
     *
     * @return the value
     */
    public Duration getStartupTimeout() {
        return startupTimeout;
    }

    /**
     * Sets {@code jpyrust.startup-timeout}.
     *
     * @param startupTimeout the value; see {@link #getStartupTimeout()}
     */
    public void setStartupTimeout(Duration startupTimeout) {
        this.startupTimeout = startupTimeout;
    }

    /**
     * {@code jpyrust.task-timeout}: How long one call may run before its worker is killed. Default 300 s. See {@link com.jpyrust.JPyRustBridge#timeouts(Duration, Duration)}.
     *
     * @return the value
     */
    public Duration getTaskTimeout() {
        return taskTimeout;
    }

    /**
     * Sets {@code jpyrust.task-timeout}.
     *
     * @param taskTimeout the value; see {@link #getTaskTimeout()}
     */
    public void setTaskTimeout(Duration taskTimeout) {
        this.taskTimeout = taskTimeout;
    }

    /**
     * {@code jpyrust.queue-timeout}: How long a call waits for a free worker before it throws {@code WorkerBusyException}; unset means wait. See {@link com.jpyrust.JPyRustBridge#queueTimeout(Duration)}.
     *
     * @return the value
     */
    public Duration getQueueTimeout() {
        return queueTimeout;
    }

    /**
     * Sets {@code jpyrust.queue-timeout}.
     *
     * @param queueTimeout the value; see {@link #getQueueTimeout()}
     */
    public void setQueueTimeout(Duration queueTimeout) {
        this.queueTimeout = queueTimeout;
    }

    /**
     * {@code jpyrust.model}: The YOLO model of the {@code vision} extra. Default {@code yolov8n.pt}.
     *
     * @return the value
     */
    public String getModel() {
        return model;
    }

    /**
     * Sets {@code jpyrust.model}.
     *
     * @param model the value; see {@link #getModel()}
     */
    public void setModel(String model) {
        this.model = model;
    }

    /**
     * {@code jpyrust.confidence}: The YOLO confidence threshold of the {@code vision} extra. Default 0.5.
     *
     * @return the value
     */
    public float getConfidence() {
        return confidence;
    }

    /**
     * Sets {@code jpyrust.confidence}.
     *
     * @param confidence the value; see {@link #getConfidence()}
     */
    public void setConfidence(float confidence) {
        this.confidence = confidence;
    }

    /**
     * {@code jpyrust.whisper-model}: The Whisper model of the {@code audio} extra.
     *
     * @return the value
     */
    public String getWhisperModel() {
        return whisperModel;
    }

    /**
     * Sets {@code jpyrust.whisper-model}.
     *
     * @param whisperModel the value; see {@link #getWhisperModel()}
     */
    public void setWhisperModel(String whisperModel) {
        this.whisperModel = whisperModel;
    }

    /**
     * {@code jpyrust.llm-model}: The Hugging Face model id or directory of the {@code llm} extra.
     *
     * @return the value
     */
    public String getLlmModel() {
        return llmModel;
    }

    /**
     * Sets {@code jpyrust.llm-model}.
     *
     * @param llmModel the value; see {@link #getLlmModel()}
     */
    public void setLlmModel(String llmModel) {
        this.llmModel = llmModel;
    }

    /**
     * {@code jpyrust.threads}: How many calls each worker process runs at once. Default 1. See {@link com.jpyrust.JPyRustBridge#threads(int)}.
     *
     * @return the value
     */
    public int getThreads() {
        return threads;
    }

    /**
     * Sets {@code jpyrust.threads}.
     *
     * @param threads the value; see {@link #getThreads()}
     */
    public void setThreads(int threads) {
        this.threads = threads;
    }

    /**
     * {@code jpyrust.llm-backend}: How the {@code llm} extra runs the model: {@code transformers} (default) or {@code mlx}. See {@link com.jpyrust.JPyRustBridge#llmBackend(String)}.
     *
     * @return the value
     */
    public String getLlmBackend() {
        return llmBackend;
    }

    /**
     * Sets {@code jpyrust.llm-backend}.
     *
     * @param llmBackend the value; see {@link #getLlmBackend()}
     */
    public void setLlmBackend(String llmBackend) {
        this.llmBackend = llmBackend;
    }

    /**
     * {@code jpyrust.embedding-model}: The Hugging Face model id or directory of the {@code embedding} extra.
     *
     * @return the value
     */
    public String getEmbeddingModel() {
        return embeddingModel;
    }

    /**
     * Sets {@code jpyrust.embedding-model}.
     *
     * @param embeddingModel the value; see {@link #getEmbeddingModel()}
     */
    public void setEmbeddingModel(String embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    /**
     * {@code jpyrust.spin-wait}: How long to keep checking for the next message before sleeping, up to 10 ms. Default 0 (off). See {@link com.jpyrust.JPyRustBridge#spinWait(Duration)}.
     *
     * @return the value
     */
    public Duration getSpinWait() {
        return spinWait;
    }

    /**
     * Sets {@code jpyrust.spin-wait}.
     *
     * @param spinWait the value; see {@link #getSpinWait()}
     */
    public void setSpinWait(Duration spinWait) {
        this.spinWait = spinWait;
    }

    /**
     * {@code jpyrust.remote}: The {@code host:port} of a remote agent to run calls on instead of local workers (experimental). See {@link com.jpyrust.JPyRustBridge#remote(String, String)}.
     *
     * @return the value
     */
    public String getRemote() {
        return remote;
    }

    /**
     * Sets {@code jpyrust.remote}.
     *
     * @param remote the value; see {@link #getRemote()}
     */
    public void setRemote(String remote) {
        this.remote = remote;
    }

    /**
     * {@code jpyrust.remote-token}: The remote agent's token.
     *
     * @return the value
     */
    public String getRemoteToken() {
        return remoteToken;
    }

    /**
     * Sets {@code jpyrust.remote-token}.
     *
     * @param remoteToken the value; see {@link #getRemoteToken()}
     */
    public void setRemoteToken(String remoteToken) {
        this.remoteToken = remoteToken;
    }

    /**
     * {@code jpyrust.remote-compression}: Whether to compress the data of remote calls. Default {@code false}. See {@link com.jpyrust.JPyRustBridge#remoteCompression(boolean)}.
     *
     * @return the value
     */
    public boolean isRemoteCompression() {
        return remoteCompression;
    }

    /**
     * Sets {@code jpyrust.remote-compression}.
     *
     * @param remoteCompression the value; see {@link #isRemoteCompression()}
     */
    public void setRemoteCompression(boolean remoteCompression) {
        this.remoteCompression = remoteCompression;
    }
}
