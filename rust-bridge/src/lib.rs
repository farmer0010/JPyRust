use jni::objects::{JByteArray, JObject, JString, JValue};
use jni::refs::Weak;
use jni::strings::JNIString;
use jni::sys::{jbyteArray, jlong};
use jni::{jni_sig, jni_str, Env, EnvUnowned, JavaVM, Outcome};
use std::fs::File;
use std::io::{Read, Write, BufRead, BufReader, BufWriter};
use std::cell::RefCell;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::collections::HashMap;
use std::process::{Command, Child, Stdio, ChildStdin, ChildStderr};
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex, MutexGuard, Weak as WeakArc};
use std::time::{Duration, Instant};

const INITIAL_SHM_SIZE: usize = 1024 * 1024;
const MAX_SHM_SIZE: usize = 256 * 1024 * 1024;
const MAX_REF_SIZE: usize = 2048 * 1024 * 1024;
const INPUT_SHM_UNAVAILABLE: &str = "Input SHMEM read failed";
const SHUTDOWN_GRACE: Duration = Duration::from_secs(3);

const BASE_EXCEPTION: &str = "com/jpyrust/JPyRustException";
const TASK_FAILED: &str = "com/jpyrust/TaskFailedException";
const WORKER_TIMEOUT: &str = "com/jpyrust/WorkerTimeoutException";
const WORKER_CRASHED: &str = "com/jpyrust/WorkerCrashedException";
const GPU_OUT_OF_MEMORY: &str = "com/jpyrust/GpuOutOfMemoryException";

#[cfg(target_os = "windows")]
type Shm = CustomShmem;
#[cfg(not(target_os = "windows"))]
type Shm = shared_memory::Shmem;

struct Failure {
    class: &'static str,
    message: String,
}

impl From<String> for Failure {
    fn from(message: String) -> Self {
        Failure { class: BASE_EXCEPTION, message }
    }
}

impl From<&str> for Failure {
    fn from(message: &str) -> Self {
        Failure::from(message.to_string())
    }
}

#[derive(Debug)]
enum DaemonError {
    Task(String),
    Timeout(String),
    Broken(String),
}

impl DaemonError {
    fn into_failure(self) -> Failure {
        match self {
            DaemonError::Task(message) if is_gpu_out_of_memory(&message) => {
                Failure { class: GPU_OUT_OF_MEMORY, message: without_gpu_oom_marker(message) }
            }
            DaemonError::Task(message) => Failure { class: TASK_FAILED, message },
            DaemonError::Timeout(message) => Failure { class: WORKER_TIMEOUT, message },
            DaemonError::Broken(message) => Failure { class: WORKER_CRASHED, message },
        }
    }
}

type LaneSenders = Arc<Mutex<Option<HashMap<u32, Sender<String>>>>>;

struct DaemonProcess {
    child: Mutex<Child>,
    spin: Duration,
    stdin: Mutex<Option<BufWriter<ChildStdin>>>,
    lanes: LaneSenders,
}

impl DaemonProcess {
    fn start(mut child: Child, spin: Duration) -> Result<(Arc<DaemonProcess>, Receiver<String>), Failure> {
        let stdin = child.stdin.take().ok_or("Failed to capture stdin")?;
        let stdout = child.stdout.take().ok_or("Failed to capture stdout")?;
        let lanes: LaneSenders = Arc::new(Mutex::new(Some(HashMap::new())));
        let (control_tx, control_rx) = mpsc::channel();
        let routes = lanes.clone();
        std::thread::spawn(move || {
            #[cfg(unix)]
            if !spin.is_zero() {
                spin_read_lines(stdout, spin, |line| route(&routes, &control_tx, line.trim()));
                *lock(&routes) = None;
                return;
            }
            let mut reader = BufReader::new(stdout);
            let mut line = String::new();
            loop {
                line.clear();
                match reader.read_line(&mut line) {
                    Ok(0) | Err(_) => break,
                    Ok(_) => route(&routes, &control_tx, line.trim()),
                }
            }
            *lock(&routes) = None;
        });
        let process = DaemonProcess { child: Mutex::new(child), spin, stdin: Mutex::new(Some(BufWriter::new(stdin))), lanes };
        Ok((Arc::new(process), control_rx))
    }

    fn attach(&self, lane: u32) -> Receiver<String> {
        let (tx, rx) = mpsc::channel();
        if let Some(lanes) = lock(&self.lanes).as_mut() {
            lanes.insert(lane, tx);
        }
        rx
    }

    fn send(&self, lane: u32, line: &str) -> std::io::Result<()> {
        let mut stdin = lock(&self.stdin);
        let stdin = stdin.as_mut().ok_or(std::io::ErrorKind::BrokenPipe)?;
        write!(stdin, "@{} {}", lane, line)?;
        stdin.flush()
    }

    fn is_running(&self) -> bool {
        matches!(lock(&self.child).try_wait(), Ok(None))
    }

    fn kill(&self) {
        let mut child = lock(&self.child);
        let _ = child.kill();
        let _ = child.wait();
    }

    // Closing stdin lets the worker leave its loop and exit normally, so Python releases what it holds (a SIGKILL
    // leaves multiprocessing semaphores behind and resource_tracker warns about them). Drop kills it if it is
    // still running after `grace`.
    fn shut_down(&self, grace: Duration) -> Option<std::process::ExitStatus> {
        *lock(&self.stdin) = None;
        let deadline = Instant::now() + grace;
        while Instant::now() < deadline {
            if let Ok(Some(status)) = lock(&self.child).try_wait() {
                return Some(status);
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        None
    }
}

impl Drop for DaemonProcess {
    fn drop(&mut self) {
        self.kill();
    }
}

fn route(routes: &LaneSenders, control: &Sender<String>, line: &str) {
    if let Some((lane, rest)) = line.strip_prefix('@').and_then(|l| l.split_once(' ')) {
        if let Ok(lane) = lane.parse::<u32>() {
            if let Some(tx) = lock(routes).as_ref().and_then(|lanes| lanes.get(&lane)) {
                let _ = tx.send(rest.to_string());
            }
            return;
        }
    }
    let _ = control.send(line.to_string());
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

#[cfg(unix)]
fn spin_read_lines<F: FnMut(&str)>(stdout: std::process::ChildStdout, spin: Duration, mut on_line: F) {
    use std::os::fd::AsRawFd;
    let fd = stdout.as_raw_fd();
    unsafe {
        let flags = libc::fcntl(fd, libc::F_GETFL);
        libc::fcntl(fd, libc::F_SETFL, flags | libc::O_NONBLOCK);
    }
    let mut pending: Vec<u8> = Vec::new();
    let mut chunk = [0u8; 65536];
    loop {
        while let Some(newline) = pending.iter().position(|&b| b == b'\n') {
            let line: Vec<u8> = pending.drain(..=newline).collect();
            on_line(&String::from_utf8_lossy(&line));
        }
        let spin_until = Instant::now() + spin;
        let read = loop {
            let n = unsafe { libc::read(fd, chunk.as_mut_ptr().cast(), chunk.len()) };
            if n >= 0 {
                break n as usize;
            }
            let err = std::io::Error::last_os_error();
            if err.kind() == std::io::ErrorKind::Interrupted {
                continue;
            }
            if err.kind() != std::io::ErrorKind::WouldBlock {
                return;
            }
            if Instant::now() < spin_until {
                std::hint::spin_loop();
            } else {
                let mut poll = libc::pollfd { fd, events: libc::POLLIN, revents: 0 };
                unsafe { libc::poll(&mut poll, 1, -1) };
            }
        };
        if read == 0 {
            return;
        }
        pending.extend_from_slice(&chunk[..read]);
    }
}

fn wait_for_line<F: Fn(&str) -> bool>(
    lines: &Receiver<String>,
    timeout: Duration,
    spin: Duration,
    accept: F,
) -> Result<String, DaemonError> {
    let deadline = Instant::now() + timeout;
    let spin_until = Instant::now() + spin;
    while Instant::now() < spin_until {
        match lines.try_recv() {
            Ok(line) if accept(&line) => return Ok(line),
            Ok(_) => {}
            Err(mpsc::TryRecvError::Empty) => std::hint::spin_loop(),
            Err(mpsc::TryRecvError::Disconnected) => return Err(DaemonError::Broken("Python daemon closed".to_string())),
        }
    }
    loop {
        let remaining = deadline.saturating_duration_since(Instant::now());
        match lines.recv_timeout(remaining) {
            Ok(line) if accept(&line) => return Ok(line),
            Ok(_) => {}
            Err(RecvTimeoutError::Timeout) => {
                return Err(DaemonError::Timeout(format!(
                    "Timed out after {}s waiting for Python daemon",
                    timeout.as_secs_f64()
                )))
            }
            Err(RecvTimeoutError::Disconnected) => return Err(DaemonError::Broken("Python daemon closed".to_string())),
        }
    }
}

struct Lane {
    id: u32,
    process: Arc<DaemonProcess>,
    lines: Receiver<String>,
}

#[derive(Default)]
struct DaemonGroup {
    current: Mutex<Option<Arc<DaemonProcess>>>,
    next_lane: AtomicU32,
}

// Closing the bridge lets the worker exit on its own; restarts after a timeout or crash still kill it right away.
impl Drop for DaemonGroup {
    fn drop(&mut self) {
        if let Some(process) = lock(&self.current).take() {
            process.shut_down(SHUTDOWN_GRACE);
        }
    }
}

struct SharedBuffer {
    name: String,
    shm: Shm,
    capacity: usize,
}

/// Shared memory that outlives the call that filled it. Java owns it through ArrayRef, not the worker, so any worker
/// can read it and it survives a worker crash or restart.
struct RefBuffer {
    buffer: Option<SharedBuffer>,
    length: usize,
    // A task still holds a view of this memory, so its contents must never be replaced.
    viewed: AtomicBool,
    spares: WeakArc<Spares>,
}

impl RefBuffer {
    fn create(spares: &Arc<Spares>, name: String, data: &dyn Input) -> Result<RefBuffer, Failure> {
        let length = data.size();
        let mut buffer = match spares.take(length) {
            Some(buffer) => buffer,
            None => {
                let capacity = ref_capacity(length);
                if capacity > INITIAL_SHM_SIZE && capacity > ref_budget() {
                    return Err(format!("No room for a {} byte array in shared memory (limit {} bytes)", length, ref_budget()).into());
                }
                let shm = create_shmem_permissive(&name, capacity)?;
                SharedBuffer { name, shm, capacity }
            }
        };
        data.copy_to(unsafe { &mut buffer.shm.as_slice_mut()[..length] })?;
        Ok(RefBuffer::adopt(spares, buffer, length))
    }

    fn adopt(spares: &Arc<Spares>, buffer: SharedBuffer, length: usize) -> RefBuffer {
        RefBuffer { buffer: Some(buffer), length, viewed: AtomicBool::new(false), spares: Arc::downgrade(spares) }
    }

    fn shared(&self) -> &SharedBuffer {
        self.buffer.as_ref().expect("the buffer is taken only on drop")
    }

    fn bytes(&self) -> &[u8] {
        unsafe { &self.shared().shm.as_slice()[..self.length] }
    }
}

impl Drop for RefBuffer {
    fn drop(&mut self) {
        if let (Some(buffer), false, Some(spares)) = (self.buffer.take(), *self.viewed.get_mut(), self.spares.upgrade()) {
            spares.put(buffer);
        }
    }
}

/// Buffers of closed references, kept for the next output: new shared memory costs a zeroed page per 4 KB.
#[derive(Default)]
struct Spares(Mutex<Vec<SharedBuffer>>);

impl Spares {
    const MAX_BUFFERS: usize = 4;

    fn take(&self, needed: usize) -> Option<SharedBuffer> {
        let mut buffers = lock(&self.0);
        let best = (0..buffers.len()).filter(|&i| buffers[i].capacity >= needed).min_by_key(|&i| buffers[i].capacity)?;
        Some(buffers.swap_remove(best))
    }

    fn put(&self, buffer: SharedBuffer) {
        if buffer.capacity > MAX_SHM_SIZE {
            return;
        }
        let mut buffers = lock(&self.0);
        buffers.push(buffer);
        if buffers.len() > Self::MAX_BUFFERS {
            buffers.remove(0);
        }
    }
}

struct OpenStream {
    task_type: String,
    request_id: String,
    output_capacity: Option<usize>,
    awaiting_ack: bool,
}

#[derive(Default)]
struct Session {
    daemon: Option<Lane>,
    input: Option<SharedBuffer>,
    output: Option<SharedBuffer>,
    wanted_output: usize,
    wanted_ref_output: usize,
    generation: u32,
    shm_disabled: bool,
    stream: Option<OpenStream>,
}

struct BridgeState {
    spares: Arc<Spares>,
    session: Mutex<Session>,
    group: Arc<DaemonGroup>,
    lane: u32,
    work_dir: String,
    session_key: String,
    instance_id: String,
    java_vm: JavaVM,
    bridge_obj: Weak<JObject<'static>>,
    model_path: String,
    confidence: f32,
    whisper_model_path: String,
    startup_timeout: Duration,
    task_timeout: Duration,
    spin: Duration,
    device: String,
}


impl BridgeState {
    // Only called from native methods, so the thread is already attached and this does not attach a new one (jni
    // 0.22 has no daemon attachments, and a new non-daemon attachment could hold up JVM exit).
    fn log_to_java(&self, level: &str, msg: &str) {
        let logged = self.java_vm.attach_current_thread(|env| -> jni::errors::Result<bool> {
            let Some(bridge) = self.bridge_obj.upgrade_local(env)? else {
                return Ok(false);
            };
            let l_str = env.new_string(level)?;
            let m_str = env.new_string(msg)?;
            env.call_method(
                &bridge,
                jni_str!("log"),
                jni_sig!("(Ljava/lang/String;Ljava/lang/String;)V"),
                &[JValue::Object(&l_str), JValue::Object(&m_str)],
            )?;
            Ok(true)
        });
        match logged {
            Ok(true) => {}
            Ok(false) => eprintln!("[Rust-Fallback] [{}] {}", level, msg),
            Err(_) => eprintln!("[Rust-Fallback] (Java Threw) [{}] {}", level, msg),
        }
    }

    fn forward_stderr(&self, stderr: ChildStderr) {
        let vm = self.java_vm.clone();
        let target = self
            .java_vm
            .attach_current_thread(|env| -> jni::errors::Result<_> {
                match self.bridge_obj.upgrade_local(env)? {
                    Some(bridge) => Ok(Some(env.new_weak_ref(&bridge)?)),
                    None => Ok(None),
                }
            })
            .ok()
            .flatten();
        std::thread::spawn(move || {
            for line in BufReader::new(stderr).lines() {
                let Ok(line) = line else { break };
                let logged = target.as_ref().map(|target| {
                    vm.attach_current_thread_for_scope(|env| -> jni::errors::Result<bool> {
                        let Some(bridge) = target.upgrade_local(env)? else {
                            return Ok(false);
                        };
                        let level = env.new_string("WARN")?;
                        let message = env.new_string(format!("[python] {}", line))?;
                        env.call_method(
                            &bridge,
                            jni_str!("log"),
                            jni_sig!("(Ljava/lang/String;Ljava/lang/String;)V"),
                            &[JValue::Object(&level), JValue::Object(&message)],
                        )?;
                        Ok(true)
                    })
                });
                if !matches!(logged, Some(Ok(true))) {
                    eprintln!("{}", line);
                }
            }
        });
    }

    #[cfg(target_os = "windows")]
    fn find_python_executable(&self) -> String {
        let path = format!("{}/venv/Scripts/python.exe", self.work_dir);
        if std::path::Path::new(&path).exists() {
            return path;
        }
        self.log_to_java("WARN", "[Rust] Embedded Python not found. Falling back to 'python'.");
        "python".to_string()
    }

    #[cfg(not(target_os = "windows"))]
    fn find_python_executable(&self) -> String {
        let venv_path = format!("{}/venv/bin/python3", self.work_dir);
        if std::path::Path::new(&venv_path).exists() {
            return venv_path;
        }

        for cmd in ["python3", "python"] {
            if let Ok(output) = Command::new("which").arg(cmd).output() {
                if output.status.success() {
                    return cmd.to_string();
                }
            }
        }

        self.log_to_java("WARN", "[Rust] venv Python not found. Falling back to 'python3'.");
        "python3".to_string()
    }

    fn spawn_python_daemon(&self) -> Result<Arc<DaemonProcess>, Failure> {
        let python_exe = self.find_python_executable();
        let script_path = format!("{}/ai_worker.py", self.work_dir);

        let mut child_cmd = Command::new(&python_exe);
        child_cmd.arg(&script_path).arg("--daemon");
        child_cmd.arg("--mem-key").arg(&self.session_key);
        child_cmd.arg("--instance-id").arg(&self.instance_id);
        // 버그 수정: 이전에는 initNative가 받은 model_path/confidence가 BridgeState에
        // 저장조차 되지 않아 여기서 Python에 전달되지 않았다(항상 argparse 기본값만 사용됨).
        child_cmd.arg("--model").arg(&self.model_path);
        child_cmd.arg("--conf").arg(self.confidence.to_string());
        if !self.whisper_model_path.is_empty() {
            child_cmd.arg("--whisper-model").arg(&self.whisper_model_path);
        }
        child_cmd.arg("--work-dir").arg(&self.work_dir);
        child_cmd.env("PYTHONIOENCODING", "utf-8");
        child_cmd.env("PYTHONPATH", &self.work_dir);
        if !self.device.is_empty() {
            child_cmd.env("JPYRUST_DEVICE", &self.device);
            child_cmd.env("CUDA_VISIBLE_DEVICES", self.device.strip_prefix("cuda:").unwrap_or(""));
        }
        if !self.spin.is_zero() {
            child_cmd.env("JPYRUST_WORKER_SPIN_US", self.spin.as_micros().to_string());
        }

        let mut child = child_cmd
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .map_err(|e| format!("Failed to spawn Python daemon: {}", e))?;
        if let Some(stderr) = child.stderr.take() {
            self.forward_stderr(stderr);
        }
        let (process, control) = DaemonProcess::start(child, self.spin)?;

        wait_for_line(&control, self.startup_timeout, Duration::ZERO, |line| line == "READY")
            .map_err(|e| match e {
                DaemonError::Timeout(msg) => Failure { class: WORKER_TIMEOUT, message: format!("Python daemon did not become READY: {}", msg) },
                DaemonError::Task(msg) | DaemonError::Broken(msg) => Failure { class: WORKER_CRASHED, message: format!("Python daemon did not become READY: {}", msg) },
            })?;

        Ok(process)
    }

    fn lock_session(&self) -> MutexGuard<'_, Session> {
        lock(&self.session)
    }

    fn ensure_daemon(&self, session: &mut Session) -> Result<(), Failure> {
        if session.daemon.as_ref().is_some_and(|lane| lane.process.is_running()) {
            return Ok(());
        }
        session.daemon = None;
        let mut current = lock(&self.group.current);
        let process = match current.as_ref() {
            Some(process) if process.is_running() => process.clone(),
            _ => {
                let process = self.spawn_python_daemon()?;
                *current = Some(process.clone());
                process
            }
        };
        let lines = process.attach(self.lane);
        session.daemon = Some(Lane { id: self.lane, process, lines });
        Ok(())
    }

    fn fail_daemon(&self, session: &mut Session) {
        if let Some(lane) = session.daemon.take() {
            lane.process.kill();
            let mut current = lock(&self.group.current);
            if current.as_ref().is_some_and(|process| Arc::ptr_eq(process, &lane.process)) {
                *current = None;
            }
        }
    }

    fn start_daemon(&self) -> Result<(), Failure> {
        let mut session = self.lock_session();
        self.ensure_daemon(&mut session)
    }

    fn write_line(&self, session: &mut Session, line: &str) -> Result<(), DaemonError> {
        let lane = session.daemon.as_ref().ok_or_else(|| DaemonError::Broken("Python daemon is not running".to_string()))?;
        let written = lane.process.send(lane.id, line).map_err(|e| DaemonError::Broken(e.to_string()));
        if written.is_err() {
            self.fail_daemon(session);
        }
        written
    }

    fn read_stream_line(&self, session: &mut Session, task_type: &str) -> Result<String, DaemonError> {
        let lane = session.daemon.as_ref().ok_or_else(|| DaemonError::Broken("Python daemon is not running".to_string()))?;
        let result = wait_for_line(&lane.lines, self.task_timeout, lane.process.spin, |line| {
                line.starts_with("CHUNK") || line == "END" || line.starts_with("ERROR")
            })
            .map_err(|e| match e {
                DaemonError::Timeout(msg) => DaemonError::Timeout(format!("{} (stream {}, restarting daemon)", msg, task_type)),
                DaemonError::Broken(msg) => DaemonError::Broken(format!("{} (stream {}, restarting daemon)", msg, task_type)),
                other => other,
            });
        if result.is_err() {
            self.fail_daemon(session);
        }
        result
    }

    fn stream_start(&self, task_type: &str, request_id: &str, metadata: &str, data: &dyn Input) -> Result<(), Failure> {
        check_command_fields(task_type, request_id, metadata)?;
        let mut session = self.lock_session();
        if session.stream.is_some() {
            return Err("A stream is already open on this worker".into());
        }
        self.ensure_daemon(&mut session)?;
        let mut output_capacity = None;
        let mut command_metadata = metadata.to_string();
        if !session.shm_disabled {
            match self.prepare_shm(&mut session, metadata, data) {
                Ok((shm_metadata, capacity)) => {
                    command_metadata = shm_metadata;
                    output_capacity = Some(capacity);
                }
                Err(ShmFailure::Unavailable(reason)) => {
                    self.log_to_java("WARN", &format!("[IPC] Shared memory unavailable ({}), using files", reason));
                    session.shm_disabled = true;
                }
                Err(ShmFailure::TooLarge) => {}
                Err(ShmFailure::Daemon(e)) => return Err(e.into_failure()),
                Err(ShmFailure::Other(msg)) => return Err(msg.into()),
            }
        }
        if output_capacity.is_none() {
            let input_file = format!("{}/input_{}.dat", self.work_dir, request_id);
            write_data_file(&input_file, &data.to_vec()?)
                .map_err(|e| Failure::from(format!("Failed to write input file {}: {}", input_file, e)))?;
        }
        let command = format!("STREAM {} {} {}\n", task_type, request_id, command_metadata);
        self.write_line(&mut session, &command).map_err(DaemonError::into_failure)?;
        session.stream = Some(OpenStream {
            task_type: task_type.to_string(),
            request_id: request_id.to_string(),
            output_capacity,
            awaiting_ack: false,
        });
        Ok(())
    }

    fn stream_next(&self) -> Result<Option<Vec<u8>>, Failure> {
        let mut session = self.lock_session();
        let (task_type, request_id, output_capacity, awaiting_ack) = match session.stream.as_ref() {
            Some(open) => (open.task_type.clone(), open.request_id.clone(), open.output_capacity, open.awaiting_ack),
            None => return Ok(None),
        };
        let result = self.next_chunk(&mut session, &task_type, &request_id, output_capacity, awaiting_ack);
        match &result {
            Ok(Some(_)) => {
                if let Some(open) = session.stream.as_mut() {
                    open.awaiting_ack = true;
                }
            }
            _ => self.finish_stream(&mut session, &request_id),
        }
        result
    }

    fn next_chunk(
        &self,
        session: &mut Session,
        task_type: &str,
        request_id: &str,
        output_capacity: Option<usize>,
        awaiting_ack: bool,
    ) -> Result<Option<Vec<u8>>, Failure> {
        if awaiting_ack {
            self.write_line(session, "NEXT\n").map_err(DaemonError::into_failure)?;
        }
        let response = self.read_stream_line(session, task_type).map_err(DaemonError::into_failure)?;
        if response == "END" {
            return Ok(None);
        }
        if response.starts_with("ERROR") {
            if is_gpu_out_of_memory(&response) {
                self.fail_daemon(session);
            }
            return Err(DaemonError::Task(response).into_failure());
        }
        let (length, via_file) = parse_chunk(&response)
            .ok_or_else(|| Failure::from(format!("Malformed response from Python daemon: {}", response)))?;
        if via_file || output_capacity.is_none() {
            let output_file = format!("{}/output_{}.dat", self.work_dir, request_id);
            let chunk = read_data_file(&output_file)
                .map_err(|e| Failure::from(format!("Failed to read output file {}: {}", output_file, e)));
            let _ = std::fs::remove_file(&output_file);
            return chunk.map(Some);
        }
        if length > output_capacity.unwrap_or(0) {
            return Err(format!("Chunk size {} bytes exceeds shared memory capacity", length).into());
        }
        Ok(Some(unsafe { session.output.as_ref().unwrap().shm.as_slice()[..length].to_vec() }))
    }

    fn stream_cancel(&self) -> Result<(), Failure> {
        let mut session = self.lock_session();
        let (task_type, request_id, mut awaiting_ack) = match session.stream.as_ref() {
            Some(open) => (open.task_type.clone(), open.request_id.clone(), open.awaiting_ack),
            None => return Ok(()),
        };
        let result = loop {
            if awaiting_ack {
                if let Err(e) = self.write_line(&mut session, "CANCEL\n") {
                    break Err(e.into_failure());
                }
            }
            match self.read_stream_line(&mut session, &task_type) {
                Ok(line) if line.starts_with("CHUNK") => {
                    let _ = std::fs::remove_file(format!("{}/output_{}.dat", self.work_dir, request_id));
                    awaiting_ack = true;
                }
                Ok(_) => break Ok(()),
                Err(e) => break Err(e.into_failure()),
            }
        };
        self.finish_stream(&mut session, &request_id);
        result
    }

    fn finish_stream(&self, session: &mut Session, request_id: &str) {
        session.stream = None;
        let _ = std::fs::remove_file(format!("{}/input_{}.dat", self.work_dir, request_id));
        let _ = std::fs::remove_file(format!("{}/output_{}.dat", self.work_dir, request_id));
    }

    fn send(&self, session: &mut Session, task_type: &str, request_id: &str, metadata: &str) -> Result<String, DaemonError> {
        self.ensure_daemon(session).map_err(|f| DaemonError::Broken(f.message))?;
        let result = Self::send_execute_command(session.daemon.as_ref().unwrap(), task_type, request_id, metadata, self.task_timeout);
        match &result {
            Err(DaemonError::Broken(_)) | Err(DaemonError::Timeout(_)) => self.fail_daemon(session),
            Err(DaemonError::Task(message)) if is_gpu_out_of_memory(message) => self.fail_daemon(session),
            _ => {}
        }
        result
    }

    fn send_execute_command(
        lane: &Lane,
        task_type: &str,
        request_id: &str,
        metadata: &str,
        timeout: Duration,
    ) -> Result<String, DaemonError> {
        let command = format!("EXECUTE {} {} {}\n", task_type, request_id, metadata);
        lane.process.send(lane.id, &command).map_err(|e| DaemonError::Broken(e.to_string()))?;

        let response = wait_for_line(&lane.lines, timeout, lane.process.spin, |line| {
                line.starts_with("DONE") || line.starts_with("ERROR")
            })
            .map_err(|e| match e {
                DaemonError::Timeout(msg) => DaemonError::Timeout(format!("{} (task {}, restarting daemon)", msg, task_type)),
                DaemonError::Broken(msg) => DaemonError::Broken(format!("{} (task {}, restarting daemon)", msg, task_type)),
                other => other,
            })?;

        if response.starts_with("ERROR") {
            return Err(DaemonError::Task(response));
        }
        Ok(response)
    }

    /// Runs a task and hands its output to `output` while it is still in shared memory, so the caller copies it once.
    fn execute_task<R>(
        &self,
        task_type: &str,
        request_id: &str,
        metadata: &str,
        data: &dyn Input,
        output: impl FnOnce(&[u8]) -> Result<R, Failure>,
    ) -> Result<R, Failure> {
        check_command_fields(task_type, request_id, metadata)?;
        let mut session = self.lock_session();
        if session.stream.is_some() {
            return Err("A stream is open on this worker; close it before calling another task".into());
        }
        if !session.shm_disabled {
            match self.execute_shm(&mut session, task_type, request_id, metadata, data) {
                Ok(ShmOutput::InShm(length)) => {
                    return output(unsafe { &session.output.as_ref().unwrap().shm.as_slice()[..length] });
                }
                Ok(ShmOutput::Owned(bytes)) => return output(&bytes),
                Err(ShmFailure::TooLarge) => {}
                Err(ShmFailure::Unavailable(reason)) => {
                    self.log_to_java("WARN", &format!("[IPC] Shared memory unavailable ({}), using files", reason));
                    session.shm_disabled = true;
                }
                Err(ShmFailure::Daemon(e)) => return Err(e.into_failure()),
                Err(ShmFailure::Other(msg)) => return Err(msg.into()),
            }
        }
        let bytes = self.execute_file(&mut session, task_type, request_id, metadata, data)?;
        output(&bytes)
    }

    fn reserve(&self, session: &mut Session, input: bool, needed: usize) -> Result<(), ShmFailure> {
        let current = if input { &session.input } else { &session.output };
        if current.as_ref().is_some_and(|b| b.capacity >= needed) {
            return Ok(());
        }
        let capacity = needed.max(INITIAL_SHM_SIZE).next_power_of_two();
        if capacity > INITIAL_SHM_SIZE && capacity > shm_budget() {
            return Err(ShmFailure::TooLarge);
        }
        session.generation += 1;
        let name = format!("{}_{}{}", self.session_key, if input { "i" } else { "o" }, session.generation);
        let shm = create_shmem_permissive(&name, capacity).map_err(ShmFailure::Unavailable)?;
        let buffer = Some(SharedBuffer { name, shm, capacity });
        if input {
            session.input = buffer;
        } else {
            session.output = buffer;
        }
        Ok(())
    }

    fn execute_shm(
        &self,
        session: &mut Session,
        task_type: &str,
        request_id: &str,
        metadata: &str,
        data: &dyn Input,
    ) -> Result<ShmOutput, ShmFailure> {
        let (shm_metadata, output_capacity) = self.prepare_shm(session, metadata, data)?;

        let response = match self.send(session, task_type, request_id, &shm_metadata) {
            Ok(response) => response,
            Err(DaemonError::Task(msg)) if msg.contains(INPUT_SHM_UNAVAILABLE) => return Err(ShmFailure::Unavailable(msg)),
            Err(e) => return Err(ShmFailure::Daemon(e)),
        };

        let (length, via_file) = parse_done(&response).ok_or_else(|| {
            ShmFailure::Other(format!("Malformed response from Python daemon: {}", response))
        })?;
        if via_file {
            if length > output_capacity && length <= MAX_SHM_SIZE {
                session.wanted_output = length;
            }
            let output_file = format!("{}/output_{}.dat", self.work_dir, request_id);
            let result = read_data_file(&output_file)
                .map(ShmOutput::Owned)
                .map_err(|e| ShmFailure::Other(format!("Failed to read output file {}: {}", output_file, e)));
            let _ = std::fs::remove_file(&output_file);
            return result;
        }
        if length > output_capacity {
            return Err(ShmFailure::Other(format!(
                "Output size {} bytes exceeds shared memory capacity {} bytes",
                length, output_capacity
            )));
        }
        Ok(ShmOutput::InShm(length))
    }

    /// Runs a task on an input that is already in shared memory and keeps its output there: the output buffer is
    /// detached from the session, and the next call gets a new one.
    fn execute_ref(
        &self,
        task_type: &str,
        request_id: &str,
        metadata: &str,
        input: &RefBuffer,
    ) -> Result<RefBuffer, Failure> {
        check_command_fields(task_type, request_id, metadata)?;
        let mut session = self.lock_session();
        if session.stream.is_some() {
            return Err("A stream is open on this worker; close it before calling another task".into());
        }
        let mut large = None;
        if session.wanted_ref_output > MAX_SHM_SIZE && ref_capacity(session.wanted_ref_output) <= ref_budget() {
            session.generation += 1;
            let name = format!("{}_o{}", self.session_key, session.generation);
            let capacity = ref_capacity(session.wanted_ref_output);
            large = Some(SharedBuffer { shm: create_shmem_permissive(&name, capacity)?, name, capacity });
        } else {
            if session.output.is_none() {
                session.output = self.spares.take(session.wanted_output.max(INITIAL_SHM_SIZE));
            }
            self.reserve_output(&mut session).map_err(ShmFailure::into_failure)?;
        }
        let (output_name, capacity) = {
            let output = large.as_ref().or(session.output.as_ref()).unwrap();
            (output.name.clone(), output.capacity)
        };
        let command = format!("REF {} {} {} {} {}", input.shared().name, input.length, output_name, capacity, metadata);
        let response = self.send(&mut session, task_type, request_id, &command);
        // After an error the traceback may still hold the array, so treat it as viewed.
        if !matches!(&response, Ok(line) if !line.ends_with(" VIEWED")) {
            input.viewed.store(true, Ordering::Relaxed);
        }
        let response = response.map_err(DaemonError::into_failure)?;
        let (length, via_file) = parse_done(&response)
            .ok_or_else(|| Failure::from(format!("Malformed response from Python daemon: {}", response)))?;
        if via_file {
            if length <= MAX_SHM_SIZE {
                session.wanted_output = length;
            } else {
                session.wanted_ref_output = length;
            }
            let output_file = format!("{}/output_{}.dat", self.work_dir, request_id);
            let bytes = read_data_file(&output_file)
                .map_err(|e| Failure::from(format!("Failed to read output file {}: {}", output_file, e)));
            let _ = std::fs::remove_file(&output_file);
            session.generation += 1;
            let name = format!("{}_r{}", self.session_key, session.generation);
            return RefBuffer::create(&self.spares, name, &bytes?);
        }
        if length > capacity {
            return Err(format!("Output size {} bytes exceeds shared memory capacity {} bytes", length, capacity).into());
        }
        let output = match large {
            Some(buffer) => buffer,
            None => session.output.take().unwrap(),
        };
        Ok(RefBuffer::adopt(&self.spares, output, length))
    }

    fn reserve_output(&self, session: &mut Session) -> Result<(), ShmFailure> {
        let wanted = session.wanted_output.max(INITIAL_SHM_SIZE);
        if let Err(ShmFailure::TooLarge) = self.reserve(session, false, wanted) {
            session.wanted_output = 0;
            self.reserve(session, false, INITIAL_SHM_SIZE)?;
        }
        Ok(())
    }

    fn prepare_shm(&self, session: &mut Session, metadata: &str, data: &dyn Input) -> Result<(String, usize), ShmFailure> {
        self.reserve(session, true, data.size().max(1))?;
        self.reserve_output(session)?;

        let input = session.input.as_mut().unwrap();
        data.copy_to(unsafe { &mut input.shm.as_slice_mut()[..data.size()] })
            .map_err(|e| ShmFailure::Other(e.message))?;
        let output = session.output.as_ref().unwrap();
        let shm_metadata = format!(
            "SHMEM {} {} {} {} {}",
            input.name,
            data.size(),
            output.name,
            output.capacity,
            metadata
        );
        Ok((shm_metadata, output.capacity))
    }

    fn execute_file(
        &self,
        session: &mut Session,
        task_type: &str,
        request_id: &str,
        metadata: &str,
        data: &dyn Input,
    ) -> Result<Vec<u8>, Failure> {
        let input_file = format!("{}/input_{}.dat", self.work_dir, request_id);
        let output_file = format!("{}/output_{}.dat", self.work_dir, request_id);

        let result = write_data_file(&input_file, &data.to_vec()?)
            .map_err(|e| Failure::from(format!("Failed to write input file {}: {}", input_file, e)))
            .and_then(|_| self.send(session, task_type, request_id, metadata).map_err(DaemonError::into_failure))
            .and_then(|_| {
                read_data_file(&output_file)
                    .map_err(|e| Failure::from(format!("Failed to read output file {}: {}", output_file, e)))
            });

        cleanup_files(&input_file, &output_file);
        result
    }
}

/// Where a finished task's output is: still in the output shared memory (its length), or read from a file.
enum ShmOutput {
    InShm(usize),
    Owned(Vec<u8>),
}

enum ShmFailure {
    TooLarge,
    Unavailable(String),
    Daemon(DaemonError),
    Other(String),
}

impl ShmFailure {
    fn into_failure(self) -> Failure {
        match self {
            ShmFailure::TooLarge => "Not enough shared memory for the task output".into(),
            ShmFailure::Unavailable(reason) => format!("Shared memory unavailable: {}", reason).into(),
            ShmFailure::Daemon(e) => e.into_failure(),
            ShmFailure::Other(message) => message.into(),
        }
    }
}

fn shm_budget() -> usize {
    shm_budget_up_to(MAX_SHM_SIZE)
}

fn ref_budget() -> usize {
    shm_budget_up_to(MAX_REF_SIZE)
}

fn ref_capacity(length: usize) -> usize {
    if length <= MAX_SHM_SIZE {
        length.max(INITIAL_SHM_SIZE).next_power_of_two()
    } else {
        length.div_ceil(INITIAL_SHM_SIZE) * INITIAL_SHM_SIZE
    }
}

#[cfg(target_os = "linux")]
fn shm_budget_up_to(limit: usize) -> usize {
    let path = std::ffi::CString::new("/dev/shm").unwrap();
    let mut stat: libc::statvfs = unsafe { std::mem::zeroed() };
    if unsafe { libc::statvfs(path.as_ptr(), &mut stat) } != 0 {
        return limit;
    }
    let available = stat.f_bavail as u64 * stat.f_frsize as u64;
    (available / 2).min(limit as u64) as usize
}

#[cfg(not(target_os = "linux"))]
fn shm_budget_up_to(limit: usize) -> usize {
    limit
}

const GPU_OOM_PREFIX: &str = "ERROR GPU_OOM ";

fn is_gpu_out_of_memory(message: &str) -> bool {
    message.starts_with(GPU_OOM_PREFIX)
}

fn without_gpu_oom_marker(message: String) -> String {
    match message.strip_prefix(GPU_OOM_PREFIX) {
        Some(rest) => format!("ERROR {}", rest),
        None => message,
    }
}

mod reply;
use reply::{parse_chunk, parse_done};

fn jerr(e: jni::errors::Error) -> String {
    e.to_string()
}

fn panic_message(payload: Box<dyn std::any::Any + Send>) -> String {
    if let Some(s) = payload.downcast_ref::<&str>() {
        format!("Native panic: {}", s)
    } else if let Some(s) = payload.downcast_ref::<String>() {
        format!("Native panic: {}", s)
    } else {
        "Native panic".to_string()
    }
}

// Maps a Failure to its own exception class (TaskFailedException, WorkerTimeoutException, ...) rather than the
// RuntimeException of jni's built-in error policies.
fn run_jni<'local, T, F>(unowned: &mut EnvUnowned<'local>, default: T, f: F) -> T
where
    F: FnOnce(&mut Env<'local>) -> Result<T, Failure>,
{
    let outcome = unowned.with_env_no_catch(|env| -> jni::errors::Result<T> {
        let failure = match catch_unwind(AssertUnwindSafe(|| f(env))) {
            Ok(Ok(value)) => return Ok(value),
            Ok(Err(failure)) => failure,
            Err(payload) => Failure::from(panic_message(payload)),
        };
        if !env.exception_check() {
            // throw_new returns Err(JavaException) once the exception is pending, so check for one instead.
            let _ = env.throw_new(JNIString::from(failure.class), JNIString::from(&failure.message));
            if !env.exception_check() {
                let _ = env.throw_new(jni_str!("java/lang/RuntimeException"), JNIString::from(&failure.message));
            }
        }
        Err(jni::errors::Error::JavaException)
    });
    match outcome.into_outcome() {
        Outcome::Ok(value) => value,
        _ => default,
    }
}

fn get_state<'a>(env: &mut Env, obj: &JObject) -> Result<&'a BridgeState, Failure> {
    let ptr = env.get_field(obj, jni_str!("nativePtr"), jni_sig!("J")).map_err(jerr)?.j().map_err(jerr)?;
    if ptr == 0 {
        return Err("JPyRustBridge is not initialized or already closed".into());
    }
    Ok(unsafe { &*(ptr as *const BridgeState) })
}

fn get_rust_string(env: &mut Env, s: &JString) -> Result<String, Failure> {
    s.try_to_string(env).map_err(|e| jerr(e).into())
}

fn millis(value: jlong) -> Duration {
    Duration::from_millis(value.max(1) as u64)
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_jpyrust_JPyRustBridge_initNative<'local>(
    mut env: EnvUnowned<'local>,
    obj: JObject<'local>,
    work_dir: JString<'local>,
    _source_script_dir: JString<'local>,
    model_path: JString<'local>,
    confidence: jni::sys::jfloat,
    memory_key: JString<'local>,
    whisper_model: JString<'local>,
    startup_timeout_ms: jlong,
    task_timeout_ms: jlong,
    spin_micros: jlong,
    device: JString<'local>,
    same_process_as: JObject<'local>,
) {
    run_jni(&mut env, (), |env| {
        let work_dir_str = get_rust_string(env, &work_dir)?;
        let model_path_str = get_rust_string(env, &model_path)?;
        let memory_key_str = get_rust_string(env, &memory_key)?;
        let whisper_model_str = get_rust_string(env, &whisper_model)?;
        let device_str = get_rust_string(env, &device)?;
        let instance_id = env
            .get_field(&obj, jni_str!("instanceId"), jni_sig!("Ljava/lang/String;"))
            .map_err(jerr)?
            .l()
            .map_err(jerr)?;
        let instance_id = JString::cast_local(env, instance_id).map_err(jerr)?;
        let instance_id_str = get_rust_string(env, &instance_id)?;

        let vm = env.get_java_vm().map_err(jerr)?;
        let weak_obj = env.new_weak_ref(&obj).map_err(jerr)?;

        let group = if same_process_as.is_null() {
            Arc::new(DaemonGroup::default())
        } else {
            get_state(env, &same_process_as)?.group.clone()
        };
        let lane = group.next_lane.fetch_add(1, Ordering::SeqCst);

        let state = Box::new(BridgeState {
            spares: Arc::default(),
            session: Mutex::new(Session::default()),
            group,
            lane,
            work_dir: work_dir_str,
            session_key: memory_key_str,
            instance_id: instance_id_str,
            java_vm: vm,
            bridge_obj: weak_obj,
            model_path: model_path_str,
            confidence,
            whisper_model_path: whisper_model_str,
            startup_timeout: millis(startup_timeout_ms),
            task_timeout: millis(task_timeout_ms),
            spin: if cfg!(unix) { Duration::from_micros(spin_micros.max(0) as u64) } else { Duration::ZERO },
            device: device_str,
        });

        #[cfg(unix)]
        shm_registry::clean_dead();

        if let Err(e) = state.start_daemon() {
            return Err(Failure { class: e.class, message: format!("Daemon start failed: {}", e.message) });
        }

        let state_ptr = Box::into_raw(state) as jlong;
        if let Err(e) = env.set_field(&obj, jni_str!("nativePtr"), jni_sig!("J"), JValue::Long(state_ptr)) {
            drop(unsafe { Box::from_raw(state_ptr as *mut BridgeState) });
            return Err(jerr(e).into());
        }
        Ok(())
    })
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_jpyrust_JPyRustBridge_executeTask<'local>(
    mut env: EnvUnowned<'local>,
    obj: JObject<'local>,
    _work_dir: JString<'local>,
    task_type: JString<'local>,
    request_id: JString<'local>,
    metadata: JString<'local>,
    input_data: JByteArray<'local>,
) -> jbyteArray {
    run_jni(&mut env, std::ptr::null_mut(), |env| {
        let state = get_state(env, &obj)?;

        let task_type_str = get_rust_string(env, &task_type)?;
        let request_id_str = get_rust_string(env, &request_id)?;
        let metadata_str = get_rust_string(env, &metadata)?;

        // The input is read from the Java array and the output array is created from the shared memory, one
        // after the other, so both can borrow the environment.
        let env = RefCell::new(env);
        let data = JavaBytes::new(&env, &input_data)?;
        state.execute_task(&task_type_str, &request_id_str, &metadata_str, &data, |output| {
            Ok(env.borrow_mut().byte_array_from_slice(output).map_err(jerr)?.into_raw())
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_jpyrust_JPyRustBridge_streamStart<'local>(
    mut env: EnvUnowned<'local>,
    obj: JObject<'local>,
    task_type: JString<'local>,
    request_id: JString<'local>,
    metadata: JString<'local>,
    input_data: JByteArray<'local>,
) {
    run_jni(&mut env, (), |env| {
        let state = get_state(env, &obj)?;
        let task_type_str = get_rust_string(env, &task_type)?;
        let request_id_str = get_rust_string(env, &request_id)?;
        let metadata_str = get_rust_string(env, &metadata)?;
        let env = RefCell::new(env);
        let data = JavaBytes::new(&env, &input_data)?;
        state.stream_start(&task_type_str, &request_id_str, &metadata_str, &data)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_jpyrust_JPyRustBridge_streamNext<'local>(
    mut env: EnvUnowned<'local>,
    obj: JObject<'local>,
) -> jbyteArray {
    run_jni(&mut env, std::ptr::null_mut(), |env| {
        let state = get_state(env, &obj)?;
        match state.stream_next()? {
            Some(chunk) => Ok(env.byte_array_from_slice(&chunk).map_err(jerr)?.into_raw()),
            None => Ok(std::ptr::null_mut()),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_jpyrust_JPyRustBridge_streamCancel<'local>(
    mut env: EnvUnowned<'local>,
    obj: JObject<'local>,
) {
    run_jni(&mut env, (), |env| {
        let state = get_state(env, &obj)?;
        state.stream_cancel()
    })
}

fn ref_buffer<'a>(ptr: jlong) -> Result<&'a RefBuffer, Failure> {
    if ptr == 0 {
        return Err("The array reference is closed".into());
    }
    // ArrayRef keeps the pointer valid: it frees the buffer only after the last call using it has returned.
    Ok(unsafe { &*(ptr as *const RefBuffer) })
}

#[no_mangle]
pub extern "system" fn Java_com_jpyrust_JPyRustBridge_refCreate<'local>(
    mut env: EnvUnowned<'local>,
    obj: JObject<'local>,
    name: JString<'local>,
    data: JByteArray<'local>,
) -> jlong {
    run_jni(&mut env, 0, |env| {
        let state = get_state(env, &obj)?;
        let name = get_rust_string(env, &name)?;
        let env = RefCell::new(env);
        let data = JavaBytes::new(&env, &data)?;
        Ok(Box::into_raw(Box::new(RefBuffer::create(&state.spares, name, &data)?)) as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_jpyrust_JPyRustBridge_refExecute<'local>(
    mut env: EnvUnowned<'local>,
    obj: JObject<'local>,
    task_type: JString<'local>,
    request_id: JString<'local>,
    metadata: JString<'local>,
    input: jlong,
) -> jlong {
    run_jni(&mut env, 0, |env| {
        let state = get_state(env, &obj)?;
        let task_type = get_rust_string(env, &task_type)?;
        let request_id = get_rust_string(env, &request_id)?;
        let metadata = get_rust_string(env, &metadata)?;
        let output = state.execute_ref(&task_type, &request_id, &metadata, ref_buffer(input)?)?;
        Ok(Box::into_raw(Box::new(output)) as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_jpyrust_JPyRustBridge_refLength<'local>(
    mut env: EnvUnowned<'local>,
    _class: jni::objects::JClass<'local>,
    ptr: jlong,
) -> jlong {
    run_jni(&mut env, 0, |_env| Ok(ref_buffer(ptr)?.length as jlong))
}

#[no_mangle]
pub extern "system" fn Java_com_jpyrust_JPyRustBridge_refRead<'local>(
    mut env: EnvUnowned<'local>,
    _class: jni::objects::JClass<'local>,
    ptr: jlong,
    offset: jlong,
    length: jni::sys::jint,
) -> jbyteArray {
    run_jni(&mut env, std::ptr::null_mut(), |env| {
        let bytes = ref_buffer(ptr)?.bytes();
        let range = usize::try_from(offset)
            .ok()
            .zip(usize::try_from(length).ok())
            .and_then(|(start, length)| bytes.get(start..start.checked_add(length)?))
            .ok_or_else(|| Failure::from(format!("Range {}+{} is outside the {} byte array", offset, length, bytes.len())))?;
        Ok(env.byte_array_from_slice(range).map_err(jerr)?.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_jpyrust_JPyRustBridge_refFree<'local>(
    _env: EnvUnowned<'local>,
    _class: jni::objects::JClass<'local>,
    ptr: jlong,
) {
    if ptr != 0 {
        drop(unsafe { Box::from_raw(ptr as *mut RefBuffer) });
    }
}

/// Task input, copied once from where it lives into shared memory or a file.
trait Input {
    fn size(&self) -> usize;
    fn copy_to(&self, dst: &mut [u8]) -> Result<(), Failure>;

    fn to_vec(&self) -> Result<Vec<u8>, Failure> {
        let mut bytes = vec![0; self.size()];
        self.copy_to(&mut bytes)?;
        Ok(bytes)
    }
}

impl Input for [u8] {
    fn size(&self) -> usize {
        self.len()
    }

    fn copy_to(&self, dst: &mut [u8]) -> Result<(), Failure> {
        dst.copy_from_slice(self);
        Ok(())
    }
}

impl Input for Vec<u8> {
    fn size(&self) -> usize {
        self.len()
    }

    fn copy_to(&self, dst: &mut [u8]) -> Result<(), Failure> {
        self.as_slice().copy_to(dst)
    }
}

/// A Java `byte[]`, read with GetByteArrayRegion straight into the destination.
struct JavaBytes<'a, 'e, 'local> {
    env: &'a RefCell<&'e mut Env<'local>>,
    array: &'a JByteArray<'local>,
    size: usize,
}

impl<'a, 'e, 'local> JavaBytes<'a, 'e, 'local> {
    fn new(env: &'a RefCell<&'e mut Env<'local>>, array: &'a JByteArray<'local>) -> Result<Self, Failure> {
        let size = array.len(&env.borrow()).map_err(jerr)?;
        Ok(JavaBytes { env, array, size })
    }
}

impl Input for JavaBytes<'_, '_, '_> {
    fn size(&self) -> usize {
        self.size
    }

    fn copy_to(&self, dst: &mut [u8]) -> Result<(), Failure> {
        if dst.is_empty() {
            return Ok(());
        }
        // jbyte is i8: same size and alignment as u8.
        let dst = unsafe { std::slice::from_raw_parts_mut(dst.as_mut_ptr() as *mut jni::sys::jbyte, dst.len()) };
        self.array.get_region(&self.env.borrow(), 0, dst).map_err(|e| jerr(e).into())
    }
}

#[no_mangle]
pub extern "system" fn Java_com_jpyrust_JPyRustBridge_closeNative<'local>(
    mut env: EnvUnowned<'local>,
    obj: JObject<'local>,
) {
    run_jni(&mut env, (), |env| {
        let state_ptr_value = env.get_field(&obj, jni_str!("nativePtr"), jni_sig!("J")).map_err(jerr)?.j().map_err(jerr)?;
        if state_ptr_value == 0 {
            return Ok(());
        }

        env.set_field(&obj, jni_str!("nativePtr"), jni_sig!("J"), JValue::Long(0)).map_err(jerr)?;
        drop(unsafe { Box::from_raw(state_ptr_value as *mut BridgeState) });
        Ok(())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_jpyrust_JPyRustBridge_closeNativePtr<'local>(
    _env: EnvUnowned<'local>,
    _class: jni::objects::JClass<'local>,
    state_ptr: jlong,
) {
    if state_ptr != 0 {
        drop(unsafe { Box::from_raw(state_ptr as *mut BridgeState) });
    }
}

#[cfg(target_os = "windows")]
struct CustomShmem {
    handle: windows_sys::Win32::Foundation::HANDLE,
    map_ptr: *mut u8,
    size: usize,
}

#[cfg(target_os = "windows")]
unsafe impl Send for CustomShmem {}
#[cfg(target_os = "windows")]
unsafe impl Sync for CustomShmem {}

#[cfg(target_os = "windows")]
impl CustomShmem {
    unsafe fn as_slice(&self) -> &[u8] {
        std::slice::from_raw_parts(self.map_ptr, self.size)
    }
    unsafe fn as_slice_mut(&mut self) -> &mut [u8] {
        std::slice::from_raw_parts_mut(self.map_ptr, self.size)
    }
}

#[cfg(target_os = "windows")]
impl Drop for CustomShmem {
    fn drop(&mut self) {
        use windows_sys::Win32::Foundation::CloseHandle;
        use windows_sys::Win32::System::Memory::{UnmapViewOfFile, MEMORY_MAPPED_VIEW_ADDRESS};
        unsafe {
            if !self.map_ptr.is_null() {
                let addr = MEMORY_MAPPED_VIEW_ADDRESS { Value: self.map_ptr as *mut std::ffi::c_void };
                UnmapViewOfFile(addr);
            }
            if !self.handle.is_null() {
                CloseHandle(self.handle);
            }
        }
    }
}

#[cfg(target_os = "windows")]
fn create_shmem_permissive(name: &str, size: usize) -> Result<CustomShmem, String> {
    use windows_sys::Win32::Foundation::{INVALID_HANDLE_VALUE, GetLastError, LocalFree};
    use windows_sys::Win32::Security::Authorization::ConvertStringSecurityDescriptorToSecurityDescriptorW;
    use windows_sys::Win32::Security::SECURITY_ATTRIBUTES;
    use windows_sys::Win32::System::Memory::{CreateFileMappingW, MapViewOfFile, PAGE_READWRITE, FILE_MAP_ALL_ACCESS};
    use std::ptr;
    use std::ffi::c_void;

    unsafe {
        let mut sd: *mut c_void = ptr::null_mut();
        let sddl = "D:P(A;;GA;;;OW)(A;;GA;;;SY)\0".encode_utf16().collect::<Vec<u16>>();
        if ConvertStringSecurityDescriptorToSecurityDescriptorW(sddl.as_ptr(), 1, &mut sd, ptr::null_mut()) == 0 {
            let err = GetLastError();
            eprintln!("[JPyRust-Native] SDDL conversion failed: error {}", err);
            return Err(format!("SDDL failed: {}", err));
        }
        let mut sa = SECURITY_ATTRIBUTES {
            nLength: std::mem::size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: sd,
            bInheritHandle: 0,
        };
        let name_wide = name.encode_utf16().chain(std::iter::once(0)).collect::<Vec<u16>>();
        let h_map = CreateFileMappingW(INVALID_HANDLE_VALUE, &mut sa, PAGE_READWRITE, 0, size as u32, name_wide.as_ptr());
        LocalFree(sd);

        if h_map.is_null() {
            let err = GetLastError();
            eprintln!("[JPyRust-Native] CreateFileMappingW failed: error {}", err);
            return Err(format!("Mapping failed: {}", err));
        }

        let view = MapViewOfFile(h_map, FILE_MAP_ALL_ACCESS, 0, 0, size);
        let map_ptr = view.Value as *mut u8;
        if map_ptr.is_null() {
            let err = GetLastError();
            use windows_sys::Win32::Foundation::CloseHandle;
            CloseHandle(h_map);
            eprintln!("[JPyRust-Native] MapViewOfFile failed: error {}", err);
            return Err(format!("MapViewOfFile failed: {}", err));
        }

        Ok(CustomShmem {
            handle: h_map,
            map_ptr,
            size,
        })
    }
}

#[cfg(not(target_os = "windows"))]
fn create_shmem_permissive(name: &str, size: usize) -> Result<shared_memory::Shmem, String> {
    let os_id = format!("/{}", name);
    let shm = shared_memory::ShmemConf::new().size(size).os_id(os_id).create().map_err(|e| e.to_string())?;
    shm_registry::record(name);
    Ok(shm)
}

#[cfg(unix)]
mod shm_registry {
    use std::ffi::CString;
    use std::fs::{self, DirBuilder, OpenOptions};
    use std::io::Write;
    use std::os::unix::fs::{DirBuilderExt, OpenOptionsExt};
    use std::path::{Path, PathBuf};

    fn dir() -> Option<PathBuf> {
        std::env::var_os("HOME").map(|home| PathBuf::from(home).join(".jpyrust").join("shm"))
    }

    pub fn record(name: &str) {
        if let Some(dir) = dir() {
            record_in(&dir, std::process::id(), name);
        }
    }

    pub fn clean_dead() -> usize {
        dir().map_or(0, |dir| clean_dead_in(&dir))
    }

    pub(crate) fn record_in(dir: &Path, pid: u32, name: &str) {
        if DirBuilder::new().recursive(true).mode(0o700).create(dir).is_err() {
            return;
        }
        let file = OpenOptions::new().create(true).append(true).mode(0o600).open(dir.join(pid.to_string()));
        if let Ok(mut file) = file {
            let _ = writeln!(file, "{}", name);
        }
    }

    pub(crate) fn clean_dead_in(dir: &Path) -> usize {
        let Ok(entries) = fs::read_dir(dir) else { return 0 };
        let mut removed = 0;
        for entry in entries.flatten() {
            let Some(pid) = entry.file_name().to_str().and_then(|n| n.parse::<i32>().ok()) else { continue };
            if pid <= 0 || pid as u32 == std::process::id() || alive(pid) {
                continue;
            }
            if let Ok(names) = fs::read_to_string(entry.path()) {
                removed += names.lines().filter(|name| !name.is_empty() && unlink(name)).count();
            }
            let _ = fs::remove_file(entry.path());
        }
        removed
    }

    fn alive(pid: i32) -> bool {
        let signalled = unsafe { libc::kill(pid, 0) } == 0;
        signalled || std::io::Error::last_os_error().raw_os_error() == Some(libc::EPERM)
    }

    fn unlink(name: &str) -> bool {
        CString::new(format!("/{}", name)).is_ok_and(|path| unsafe { libc::shm_unlink(path.as_ptr()) } == 0)
    }
}


fn check_command_fields(task_type: &str, request_id: &str, metadata: &str) -> Result<(), Failure> {
    if task_type.is_empty() || task_type.chars().any(|c| c.is_whitespace() || c.is_control()) {
        return Err(format!("Invalid task name {:?}: it must be non-empty with no spaces or control characters", task_type).into());
    }
    if request_id.is_empty() || !request_id.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_') {
        return Err(format!("Invalid request id {:?}", request_id).into());
    }
    if metadata.contains('\n') || metadata.contains('\r') {
        return Err("Task metadata must not contain line breaks".into());
    }
    Ok(())
}

fn create_private_file(path: &str) -> std::io::Result<File> {
    let mut options = std::fs::OpenOptions::new();
    options.write(true).create(true).truncate(true);
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(&mut options, 0o600);
    options.open(path)
}

fn write_data_file(path: &str, data: &[u8]) -> std::io::Result<()> {
    let mut file = create_private_file(path)?;
    let len = data.len();
    let header = [(len >> 24) as u8, (len >> 16) as u8, (len >> 8) as u8, len as u8];
    file.write_all(&header)?;
    file.write_all(data)?;
    file.flush()?;
    Ok(())
}

fn read_data_file(path: &str) -> std::io::Result<Vec<u8>> {
    let mut file = File::open(path)?;
    let mut header = [0u8; 4];
    file.read_exact(&mut header)?;
    let len = ((header[0] as usize) << 24) | ((header[1] as usize) << 16) | ((header[2] as usize) << 8) | (header[3] as usize);
    let mut data = vec![0u8; len];
    file.read_exact(&mut data)?;
    Ok(data)
}

fn cleanup_files(input: &str, output: &str) {
    let _ = std::fs::remove_file(input);
    let _ = std::fs::remove_file(output);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(unix)]
    #[test]
    fn segments_of_dead_processes_are_unlinked_and_live_ones_are_kept() {
        let dir = std::env::temp_dir().join(format!("jpyrust-registry-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut finished = Command::new("true").spawn().unwrap();
        let dead_pid = finished.id();
        finished.wait().unwrap();

        let name = format!("JRregistry{}", std::process::id());
        let mut shm = shared_memory::ShmemConf::new().size(4096).os_id(format!("/{}", name)).create().unwrap();
        shm.set_owner(false);
        drop(shm);
        shm_registry::record_in(&dir, dead_pid, &name);
        shm_registry::record_in(&dir, dead_pid, "JRalreadygone");
        shm_registry::record_in(&dir, std::process::id(), "JRlive");

        assert_eq!(shm_registry::clean_dead_in(&dir), 1);
        assert!(shared_memory::ShmemConf::new().os_id(format!("/{}", name)).open().is_err());
        assert!(!dir.join(dead_pid.to_string()).exists());
        assert!(dir.join(std::process::id().to_string()).exists());
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn command_fields_that_would_break_the_line_protocol_are_rejected() {
        assert!(check_command_fields("ECHO", "3f2a-9c1e_1", "a b c").is_ok());
        assert!(check_command_fields("ECHO ../../escaped", "id", "").is_err());
        assert!(check_command_fields("ECHO\n@0 EXECUTE SECRET x y", "id", "").is_err());
        assert!(check_command_fields("", "id", "").is_err());
        assert!(check_command_fields("ECHO", "../x", "").is_err());
        assert!(check_command_fields("ECHO", "id", "m\n@0 EXECUTE SECRET z w").is_err());
        assert!(check_command_fields("ECHO", "id", "m\r").is_err());
    }

    #[cfg(unix)]
    #[test]
    fn data_files_are_readable_by_the_owner_only() {
        use std::os::unix::fs::PermissionsExt;
        let path = temp_path("private_data_file");
        write_data_file(&path, b"secret").unwrap();
        assert_eq!(std::fs::metadata(&path).unwrap().permissions().mode() & 0o777, 0o600);
        std::fs::remove_file(&path).unwrap();
    }

    fn temp_path(name: &str) -> String {
        std::env::temp_dir()
            .join(format!("jpyrust_test_{}_{}", std::process::id(), name))
            .to_string_lossy()
            .into_owned()
    }

    #[test]
    fn data_file_round_trip() {
        let path = temp_path("roundtrip.dat");
        let payload = vec![0u8, 1, 2, 255, 128, 64];
        write_data_file(&path, &payload).unwrap();
        assert_eq!(read_data_file(&path).unwrap(), payload);
        std::fs::remove_file(&path).unwrap();
    }

    #[test]
    fn data_file_header_is_big_endian_length() {
        let path = temp_path("header.dat");
        write_data_file(&path, &vec![7u8; 300]).unwrap();
        let raw = std::fs::read(&path).unwrap();
        assert_eq!(&raw[..4], &[0, 0, 1, 44]);
        std::fs::remove_file(&path).unwrap();
    }

    #[test]
    fn large_ref_buffers_are_sized_to_the_megabyte() {
        const MB: usize = 1024 * 1024;
        assert_eq!(ref_capacity(10), MB);
        assert_eq!(ref_capacity(3 * MB), 4 * MB);
        assert_eq!(ref_capacity(256 * MB), 256 * MB);
        assert_eq!(ref_capacity(300 * MB + 1), 301 * MB);
    }

    #[test]
    fn truncated_data_file_is_an_error() {
        let path = temp_path("truncated.dat");
        std::fs::write(&path, [0, 0, 0, 10, 1, 2]).unwrap();
        assert!(read_data_file(&path).is_err());
        std::fs::remove_file(&path).unwrap();
    }

    #[cfg(unix)]
    fn spawn_fake_daemon(script: &str) -> (Lane, Receiver<String>) {
        spawn_fake_daemon_spinning(script, Duration::ZERO)
    }

    #[cfg(unix)]
    fn spawn_fake_daemon_spinning(script: &str, spin: Duration) -> (Lane, Receiver<String>) {
        let child = Command::new("sh")
            .arg("-c")
            .arg(script)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .spawn()
            .unwrap();
        let (process, control) = DaemonProcess::start(child, spin).ok().unwrap();
        let lines = process.attach(0);
        (Lane { id: 0, process, lines }, control)
    }

    #[cfg(unix)]
    #[test]
    fn wait_for_line_skips_noise_until_match() {
        let (_lane, control) = spawn_fake_daemon("echo noise; echo READY; sleep 5");
        let line = wait_for_line(&control, Duration::from_secs(5), Duration::ZERO, |l| l == "READY").unwrap();
        assert_eq!(line, "READY");
    }

    #[cfg(unix)]
    #[test]
    fn wait_for_line_times_out_on_silent_daemon() {
        let (lane, _control) = spawn_fake_daemon("sleep 5");
        let started = Instant::now();
        match wait_for_line(&lane.lines, Duration::from_millis(200), Duration::ZERO, |_| true) {
            Err(DaemonError::Timeout(msg)) => assert!(msg.contains("Timed out")),
            other => panic!("expected timeout, got {:?}", other),
        }
        assert!(started.elapsed() < Duration::from_secs(2));
    }

    #[cfg(unix)]
    #[test]
    fn wait_for_line_reports_closed_daemon() {
        let (lane, _control) = spawn_fake_daemon("exit 0");
        match wait_for_line(&lane.lines, Duration::from_secs(5), Duration::ZERO, |_| true) {
            Err(DaemonError::Broken(msg)) => assert_eq!(msg, "Python daemon closed"),
            other => panic!("expected closed daemon, got {:?}", other),
        }
    }

    #[cfg(unix)]
    #[test]
    fn spinning_reader_joins_split_lines_and_wakes_after_idle() {
        let spin = Duration::from_micros(50);
        let (lane, _control) =
            spawn_fake_daemon_spinning("printf '@0 DO'; sleep 0.05; echo 'NE 1'; sleep 0.2; echo '@0 DONE 2'", spin);
        assert_eq!(wait_for_line(&lane.lines, Duration::from_secs(5), spin, |_| true).unwrap(), "DONE 1");
        assert_eq!(wait_for_line(&lane.lines, Duration::from_secs(5), spin, |_| true).unwrap(), "DONE 2");
        match wait_for_line(&lane.lines, Duration::from_secs(5), spin, |_| true) {
            Err(DaemonError::Broken(msg)) => assert_eq!(msg, "Python daemon closed"),
            other => panic!("expected closed daemon, got {:?}", other),
        }
    }

    #[cfg(unix)]
    #[test]
    fn python_error_is_a_task_error() {
        let (lane, _control) = spawn_fake_daemon("read _; echo '@0 ERROR boom'; sleep 5");
        match BridgeState::send_execute_command(&lane, "YOLO", "req", "meta", Duration::from_secs(5)) {
            Err(DaemonError::Task(msg)) => assert_eq!(msg, "ERROR boom"),
            _ => panic!("expected task error"),
        }
    }

    #[cfg(unix)]
    #[test]
    fn closed_daemon_is_a_broken_error() {
        let (lane, _control) = spawn_fake_daemon("read _; exit 0");
        match BridgeState::send_execute_command(&lane, "YOLO", "req", "meta", Duration::from_secs(5)) {
            Err(DaemonError::Broken(msg)) => assert!(msg.contains("Python daemon closed")),
            _ => panic!("expected broken daemon"),
        }
    }

    #[test]
    fn done_response_reports_length_and_file_fallback() {
        assert_eq!(parse_done("DONE 42"), Some((42, false)));
        assert_eq!(parse_done("DONE 2000000 FILE"), Some((2000000, true)));
        assert_eq!(parse_done("DONE x"), None);
        assert_eq!(parse_done("ERROR boom"), None);
    }

    #[test]
    fn gpu_out_of_memory_is_recognized() {
        assert!(is_gpu_out_of_memory("ERROR GPU_OOM OutOfMemoryError: CUDA out of memory. Tried to allocate 2.00 GiB"));
        assert!(is_gpu_out_of_memory("ERROR GPU_OOM RuntimeError: MPS backend out of memory (MPS allocated: 32.00 MB)"));
        assert!(!is_gpu_out_of_memory("ERROR OutOfMemoryError: CUDA out of memory. Tried to allocate 2.00 GiB"));
        assert!(!is_gpu_out_of_memory("ERROR MemoryError: out of memory"));
        assert!(!is_gpu_out_of_memory("ERROR RuntimeError: CUDA error: device-side assert triggered"));
        let failure = DaemonError::Task("ERROR GPU_OOM OutOfMemoryError: CUDA out of memory.".to_string()).into_failure();
        assert_eq!(failure.class, GPU_OUT_OF_MEMORY);
        assert_eq!(failure.message, "ERROR OutOfMemoryError: CUDA out of memory.");
        let failure = DaemonError::Task("ERROR OutOfMemoryError: CUDA out of memory.".to_string()).into_failure();
        assert_eq!(failure.class, TASK_FAILED);
    }

    #[test]
    fn chunk_response_reports_length_and_file_fallback() {
        assert_eq!(parse_chunk("CHUNK 7"), Some((7, false)));
        assert_eq!(parse_chunk("CHUNK 3000000 FILE"), Some((3000000, true)));
        assert_eq!(parse_chunk("DONE 7"), None);
        assert_eq!(parse_chunk("END"), None);
    }

    #[cfg(unix)]
    #[test]
    fn silent_task_is_a_timeout_error() {
        let (lane, _control) = spawn_fake_daemon("read _; sleep 5");
        match BridgeState::send_execute_command(&lane, "YOLO", "req", "meta", Duration::from_millis(200)) {
            Err(DaemonError::Timeout(msg)) => assert!(msg.contains("restarting daemon")),
            other => panic!("expected timeout, got {:?}", other),
        }
    }

    #[cfg(unix)]
    #[test]
    fn done_response_is_returned() {
        let (lane, _control) = spawn_fake_daemon("read _; echo 'progress'; echo '@0 DONE 42'; sleep 5");
        match BridgeState::send_execute_command(&lane, "YOLO", "req", "meta", Duration::from_secs(5)) {
            Ok(line) => assert_eq!(line, "DONE 42"),
            _ => panic!("expected DONE"),
        }
    }

    #[cfg(unix)]
    #[test]
    fn responses_go_to_the_lane_that_asked() {
        let (lane, _control) = spawn_fake_daemon("read a; read b; echo '@1 DONE 1'; echo '@0 DONE 0'; sleep 5");
        let other = Lane { id: 1, lines: lane.process.attach(1), process: lane.process.clone() };
        lane.process.send(0, "EXECUTE A r0 x\n").unwrap();
        other.process.send(1, "EXECUTE B r1 x\n").unwrap();
        assert_eq!(wait_for_line(&other.lines, Duration::from_secs(5), Duration::ZERO, |_| true).unwrap(), "DONE 1");
        assert_eq!(wait_for_line(&lane.lines, Duration::from_secs(5), Duration::ZERO, |_| true).unwrap(), "DONE 0");
    }

    #[cfg(unix)]
    #[test]
    fn shut_down_lets_the_daemon_exit_on_end_of_input() {
        let (lane, _control) = spawn_fake_daemon("cat > /dev/null; exit 7");
        let status = lane.process.shut_down(Duration::from_secs(5)).expect("daemon should exit on its own");
        assert_eq!(status.code(), Some(7));
    }

    #[cfg(unix)]
    #[test]
    fn shut_down_gives_up_on_a_daemon_that_ignores_end_of_input() {
        let (lane, _control) = spawn_fake_daemon("sleep 30");
        let started = Instant::now();
        assert!(lane.process.shut_down(Duration::from_millis(200)).is_none());
        assert!(started.elapsed() < Duration::from_secs(5));
    }
}
