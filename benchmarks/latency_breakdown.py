import argparse
import json
import os
import platform
import shutil
import statistics
import subprocess
import sys
import tempfile
import time
from multiprocessing import shared_memory

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WORKER = os.path.join(ROOT, "python-core", "ai_worker.py")
TASKS = os.path.join(ROOT, "benchmarks", "src", "jmh", "resources", "bench_tasks", "bench_tasks.py")
PIPE_ECHO = "import sys\nfor line in sys.stdin.buffer:\n    sys.stdout.buffer.write(line)\n    sys.stdout.buffer.flush()\n"
SPIN_ECHO = ("import os\nos.set_blocking(0, False)\n"
             "while True:\n"
             "    try:\n        data = os.read(0, 4096)\n    except BlockingIOError:\n        continue\n"
             "    if not data:\n        break\n"
             "    os.write(1, data)\n")
CAPACITY = 1 << 20


def summary(samples):
    ordered = sorted(samples)
    pick = lambda q: ordered[min(len(ordered) - 1, int(q * len(ordered)))] / 1000
    return {"p50": pick(0.50), "p99": pick(0.99), "mean": statistics.fmean(ordered) / 1000}


def measure(proc, line, expected, warmup, iterations, after=None):
    samples = []
    for i in range(warmup + iterations):
        started = time.perf_counter_ns()
        proc.stdin.write(line(i))
        proc.stdin.flush()
        reply = proc.stdout.readline()
        if after:
            after()
        elapsed = time.perf_counter_ns() - started
        if not reply.startswith(expected):
            raise RuntimeError(f"unexpected reply {reply!r}")
        if i >= warmup:
            samples.append(elapsed)
    return summary(samples)


def pipe_round_trip(python, warmup, iterations):
    proc = subprocess.Popen([python, "-c", PIPE_ECHO], stdin=subprocess.PIPE, stdout=subprocess.PIPE, bufsize=0)
    try:
        return measure(proc, lambda i: b"@0 x\n", b"@0 x", warmup, iterations)
    finally:
        proc.stdin.close()
        proc.wait()


def spinning_pipe_round_trip(python, warmup, iterations):
    proc = subprocess.Popen([python, "-c", SPIN_ECHO], stdin=subprocess.PIPE, stdout=subprocess.PIPE, bufsize=0)
    out = proc.stdout.fileno()
    os.set_blocking(out, False)
    samples = []
    try:
        for i in range(warmup + iterations):
            started = time.perf_counter_ns()
            os.write(proc.stdin.fileno(), b"@0 x\n")
            reply = b""
            while not reply.endswith(b"\n"):
                try:
                    reply += os.read(out, 64)
                except BlockingIOError:
                    pass
            if i >= warmup:
                samples.append(time.perf_counter_ns() - started)
        return summary(samples)
    finally:
        proc.stdin.close()
        proc.wait()


def worker_round_trip(python, size, warmup, iterations):
    work = tempfile.mkdtemp(prefix="jpyrust-breakdown-")
    tasks = os.path.join(work, "tasks")
    os.makedirs(tasks)
    shutil.copy(TASKS, tasks)
    with open(os.path.join(work, "worker.json"), "w", encoding="utf-8") as f:
        json.dump({"extras": [], "module_dirs": [tasks], "threads": 1}, f)
    tag = f"jpb{os.getpid()}"
    shm_in = shared_memory.SharedMemory(name=f"{tag}i", create=True, size=CAPACITY)
    shm_out = shared_memory.SharedMemory(name=f"{tag}o", create=True, size=CAPACITY)
    shm_in.buf[:size] = b"x" * size
    proc = subprocess.Popen([python, WORKER, "--daemon", "--work-dir", work],
                            stdin=subprocess.PIPE, stdout=subprocess.PIPE, bufsize=0)
    try:
        for _ in range(100):
            started = proc.stdout.readline()
            if not started or started.strip() == b"READY":
                break
        if started.strip() != b"READY":
            raise RuntimeError("worker did not start")
        line = lambda i: f"@0 EXECUTE ECHO r{i} SHMEM {tag}i {size} {tag}o {CAPACITY}\n".encode()
        return measure(proc, line, f"@0 DONE {size}".encode(), warmup, iterations,
                       after=lambda: bytes(shm_out.buf[:size]))
    finally:
        try:
            proc.stdin.write(b"EXIT\n")
            proc.stdin.flush()
            proc.wait(timeout=10)
        except (OSError, subprocess.TimeoutExpired):
            proc.kill()
        for shm in (shm_in, shm_out):
            shm.close()
            shm.unlink()
        shutil.rmtree(work, ignore_errors=True)


def main():
    parser = argparse.ArgumentParser(description="Split a JPyRust call into pipe + wake-up and worker dispatch.")
    parser.add_argument("--python", default=sys.executable)
    parser.add_argument("--size", type=int, default=16)
    parser.add_argument("--warmup", type=int, default=2000)
    parser.add_argument("--iterations", type=int, default=20000)
    parser.add_argument("--java-p50", type=float, help="JMH CallLatencyBenchmark.jpyrust p50 in µs for the same size")
    args = parser.parse_args()

    version = subprocess.run([args.python, "-c", "import platform; print(platform.python_version())"],
                             capture_output=True, text=True).stdout.strip()
    pipe = pipe_round_trip(args.python, args.warmup, args.iterations)
    spin = spinning_pipe_round_trip(args.python, args.warmup, args.iterations)
    worker = worker_round_trip(args.python, args.size, args.warmup, args.iterations)

    print(f"{platform.platform()}, {platform.processor() or platform.machine()}, worker Python {version}")
    print(f"{args.iterations} samples after {args.warmup} warm-up, payload {args.size} B, times in µs")
    print(f"{'part':<44}{'p50':>8}{'p99':>8}{'mean':>8}")
    print(f"{'S  pipe round trip, both sides spinning':<44}{spin['p50']:>8.1f}{spin['p99']:>8.1f}{spin['mean']:>8.1f}")
    print(f"{'A  pipe round trip + two wake-ups':<44}{pipe['p50']:>8.1f}{pipe['p99']:>8.1f}{pipe['mean']:>8.1f}")
    print(f"{'A - S  sleeping and waking up':<44}{pipe['p50'] - spin['p50']:>8.1f}")
    print(f"{'B  worker round trip (A + dispatch, shm)':<44}{worker['p50']:>8.1f}{worker['p99']:>8.1f}{worker['mean']:>8.1f}")
    print(f"{'B - A  worker parsing, dispatch, shm I/O':<44}{worker['p50'] - pipe['p50']:>8.1f}")
    if args.java_p50 is not None:
        print(f"{'J  Java call (JMH p50, given)':<44}{args.java_p50:>8.1f}")
        print(f"{'J - B  JNI, Rust bridge, Java side':<44}{args.java_p50 - worker['p50']:>8.1f}")


if __name__ == "__main__":
    main()
