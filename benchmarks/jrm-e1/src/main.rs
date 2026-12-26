use std::ffi::CString;
use std::io::{BufRead, BufReader, IoSlice, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, ChildStdout, Command, Stdio};
use std::time::Instant;

const CAPACITY: usize = 1 << 20;

struct Segment {
    name: String,
    ptr: *mut u8,
}

impl Segment {
    fn create(name: &str) -> Segment {
        let path = CString::new(format!("/{}", name)).unwrap();
        unsafe {
            let fd = libc::shm_open(path.as_ptr(), libc::O_CREAT | libc::O_EXCL | libc::O_RDWR, 0o600);
            assert!(fd >= 0, "shm_open {}: {}", name, std::io::Error::last_os_error());
            assert_eq!(libc::ftruncate(fd, CAPACITY as libc::off_t), 0);
            let ptr = libc::mmap(std::ptr::null_mut(), CAPACITY, libc::PROT_READ | libc::PROT_WRITE, libc::MAP_SHARED, fd, 0);
            assert_ne!(ptr, libc::MAP_FAILED);
            libc::close(fd);
            Segment { name: name.to_string(), ptr: ptr.cast() }
        }
    }

    fn bytes(&self) -> &mut [u8] {
        unsafe { std::slice::from_raw_parts_mut(self.ptr, CAPACITY) }
    }
}

impl Drop for Segment {
    fn drop(&mut self) {
        let path = CString::new(format!("/{}", self.name)).unwrap();
        unsafe {
            libc::munmap(self.ptr.cast(), CAPACITY);
            libc::shm_unlink(path.as_ptr());
        }
    }
}

struct Worker {
    child: Child,
    stdin: ChildStdin,
    stdout: BufReader<ChildStdout>,
    input: Segment,
    output: Segment,
    line: String,
    calls: u64,
}

impl Worker {
    fn start(python: &str, root: &Path) -> Worker {
        let work = std::env::temp_dir().join(format!("jrm-e1-{}", std::process::id()));
        let tasks = work.join("tasks");
        std::fs::create_dir_all(&tasks).unwrap();
        std::fs::copy(root.join("benchmarks/src/jmh/resources/bench_tasks/bench_tasks.py"), tasks.join("bench_tasks.py")).unwrap();
        std::fs::write(
            work.join("worker.json"),
            format!("{{\"extras\": [], \"module_dirs\": [\"{}\"], \"threads\": 1}}", tasks.display()),
        )
        .unwrap();
        let tag = format!("jre{}", std::process::id());
        let input = Segment::create(&format!("{}i", tag));
        let output = Segment::create(&format!("{}o", tag));
        let mut child = Command::new(python)
            .arg(root.join("python-core/ai_worker.py"))
            .arg("--daemon")
            .arg("--work-dir")
            .arg(&work)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .spawn()
            .unwrap();
        let stdin = child.stdin.take().unwrap();
        let mut stdout = BufReader::new(child.stdout.take().unwrap());
        let mut line = String::new();
        loop {
            line.clear();
            assert!(stdout.read_line(&mut line).unwrap() > 0, "worker exited before READY");
            if line.trim() == "READY" {
                break;
            }
        }
        Worker { child, stdin, stdout, input, output, line, calls: 0 }
    }

    fn echo(&mut self, size: usize) -> usize {
        self.calls += 1;
        write!(
            self.stdin,
            "@0 EXECUTE ECHO r{} SHMEM {} {} {} {}\n",
            self.calls, self.input.name, size, self.output.name, CAPACITY
        )
        .unwrap();
        self.stdin.flush().unwrap();
        self.line.clear();
        self.stdout.read_line(&mut self.line).unwrap();
        let reply = self.line.trim();
        reply.strip_prefix("@0 DONE ").and_then(|n| n.parse().ok()).unwrap_or_else(|| panic!("bad reply {:?}", reply))
    }
}

impl Drop for Worker {
    fn drop(&mut self) {
        let _ = self.stdin.write_all(b"EXIT\n");
        let _ = self.stdin.flush();
        let _ = self.child.wait();
    }
}

fn write_frame(stream: &mut TcpStream, payload: &[u8]) {
    let header = (payload.len() as u32).to_le_bytes();
    let mut slices = [IoSlice::new(&header), IoSlice::new(payload)];
    let mut slices: &mut [IoSlice] = &mut slices;
    while !slices.is_empty() {
        let n = stream.write_vectored(slices).unwrap();
        assert!(n > 0);
        IoSlice::advance_slices(&mut slices, n);
    }
}

fn read_frame_into(stream: &mut TcpStream, dst: &mut [u8]) -> Option<usize> {
    let mut header = [0u8; 4];
    if stream.read_exact(&mut header).is_err() {
        return None;
    }
    let size = u32::from_le_bytes(header) as usize;
    stream.read_exact(&mut dst[..size]).unwrap();
    Some(size)
}

fn agent(python: &str, root: &Path, listen: &str) {
    let mut worker = Worker::start(python, root);
    let listener = TcpListener::bind(listen).unwrap();
    println!("LISTENING {}", listener.local_addr().unwrap());
    let (mut stream, _) = listener.accept().unwrap();
    stream.set_nodelay(true).unwrap();
    while let Some(size) = read_frame_into(&mut stream, worker.input.bytes()) {
        let done = worker.echo(size);
        write_frame(&mut stream, &worker.output.bytes()[..done]);
    }
}

fn percentiles(mut samples: Vec<f64>) -> String {
    samples.sort_by(|a, b| a.partial_cmp(b).unwrap());
    let at = |p: f64| samples[((samples.len() as f64 - 1.0) * p).round() as usize];
    format!("p50 {:8.1}  p90 {:8.1}  p99 {:8.1}  p99.9 {:8.1}", at(0.5), at(0.9), at(0.99), at(0.999))
}

fn payload(size: usize) -> Vec<u8> {
    (0..size).map(|i| (i * 31 % 251) as u8).collect()
}

fn local(python: &str, root: &Path, sizes: &[usize], warmup: usize, iterations: usize, gap_us: u64) {
    let mut worker = Worker::start(python, root);
    for &size in sizes {
        let data = payload(size);
        let mut samples = Vec::with_capacity(iterations);
        for i in 0..warmup + iterations {
            if gap_us > 0 {
                std::thread::sleep(std::time::Duration::from_micros(gap_us));
            }
            let started = Instant::now();
            worker.input.bytes()[..size].copy_from_slice(&data);
            let done = worker.echo(size);
            let mut out = vec![0u8; done];
            out.copy_from_slice(&worker.output.bytes()[..done]);
            let elapsed = started.elapsed().as_secs_f64() * 1e6;
            assert_eq!(out, data);
            if i >= warmup {
                samples.push(elapsed);
            }
        }
        println!("T0' shm {:>5}us gap {:>8} B  {}", gap_us, size, percentiles(samples));
    }
}

fn client(connect: &str, sizes: &[usize], warmup: usize, iterations: usize, gap_us: u64) {
    let mut stream = TcpStream::connect(connect).unwrap();
    stream.set_nodelay(true).unwrap();
    let mut reply = vec![0u8; CAPACITY];
    for &size in sizes {
        let data = payload(size);
        let mut samples = Vec::with_capacity(iterations);
        for i in 0..warmup + iterations {
            if gap_us > 0 {
                std::thread::sleep(std::time::Duration::from_micros(gap_us));
            }
            let started = Instant::now();
            write_frame(&mut stream, &data);
            let got = read_frame_into(&mut stream, &mut reply).unwrap();
            let elapsed = started.elapsed().as_secs_f64() * 1e6;
            assert_eq!(&reply[..got], &data[..]);
            if i >= warmup {
                samples.push(elapsed);
            }
        }
        println!("T1 tcp {:>5}us gap {:>8} B  {}", gap_us, size, percentiles(samples));
    }
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let value = |flag: &str, default: &str| -> String {
        args.iter().position(|a| a == flag).and_then(|i| args.get(i + 1)).cloned().unwrap_or_else(|| default.to_string())
    };
    let root = PathBuf::from(value("--root", "../.."));
    let python = value("--python", "python3");
    let sizes: Vec<usize> = value("--sizes", "16,65536,1048576").split(',').map(|s| s.parse().unwrap()).collect();
    let warmup: usize = value("--warmup", "2000").parse().unwrap();
    let iterations: usize = value("--iterations", "20000").parse().unwrap();
    let gap: u64 = value("--gap-us", "0").parse().unwrap();
    match args.get(1).map(String::as_str) {
        Some("agent") => agent(&python, &root, &value("--listen", "127.0.0.1:0")),
        Some("local") => local(&python, &root, &sizes, warmup, iterations, gap),
        Some("client") => client(&value("--connect", "127.0.0.1:7070"), &sizes, warmup, iterations, gap),
        _ => eprintln!("usage: jrm-e1 agent|local|client [--python P] [--root DIR] [--listen ADDR] [--connect ADDR] [--sizes 16,65536] [--gap-us N]"),
    }
}
