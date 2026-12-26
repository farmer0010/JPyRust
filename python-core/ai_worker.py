import sys
import os
import struct
import time
import multiprocessing.shared_memory
import argparse
import io
import platform
import importlib.util
import glob
import collections.abc
import contextlib
import ctypes
import json
import math
import queue
import threading
import traceback
import weakref

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import jpyrust

if sys.platform == 'win32':
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8')
    sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8')

APP_START_TIME = time.time()

def detect_device():
    if os.environ.get("JPYRUST_DEVICE") == "cpu":
        return "cpu"
    try:
        import torch
    except ImportError:
        return "cpu"
    if torch.cuda.is_available():
        return "cuda"
    if torch.backends.mps.is_available():
        return "mps"
    return "cpu"

def gpu_status():
    if DEVICE == "mps":
        return mps_status()
    if DEVICE != "cuda":
        return None
    import torch
    free, total = torch.cuda.mem_get_info()
    return {
        "name": torch.cuda.get_device_name(0),
        "visible_devices": os.environ.get("CUDA_VISIBLE_DEVICES", ""),
        "memory_used_mb": (total - free) // (1024 * 1024),
        "memory_total_mb": total // (1024 * 1024),
    }

def mps_status():
    import subprocess
    import torch
    chip = subprocess.run(["sysctl", "-n", "machdep.cpu.brand_string"], capture_output=True, text=True).stdout.strip()
    status = {
        "name": chip or "Apple GPU",
        "memory_used_mb": torch.mps.driver_allocated_memory() // (1024 * 1024),
    }
    # recommended_max_memory exists from torch 2.5; the GPU shares system memory, so this is its working-set limit.
    if hasattr(torch.mps, "recommended_max_memory"):
        status["memory_total_mb"] = torch.mps.recommended_max_memory() // (1024 * 1024)
    return status

DEVICE = detect_device()

parser = argparse.ArgumentParser()
parser.add_argument("--daemon", action="store_true")
parser.add_argument("--model", type=str, default="yolov8n.pt")
parser.add_argument("--conf", type=float, default=0.5)
parser.add_argument("--whisper-model", type=str, default="")
parser.add_argument("--mem-key", type=str, default="")
parser.add_argument("--instance-id", type=str, default="default")
parser.add_argument("--work-dir", type=str, default="")
args, unknown = parser.parse_known_args()

WORK_DIR = args.work_dir if args.work_dir else os.path.expanduser(f"~/.jpyrust/{args.instance_id}")
if not os.path.exists(WORK_DIR):
    os.makedirs(WORK_DIR)

EXTRA_TASKS = {
    "YOLO": "vision",
    "EDGE_DETECT": "vision",
    "WHISPER": "audio",
    "NLP_TEXTBLOB": "ml",
    "REGRESSION": "ml",
    "LLM": "llm",
    "EMBED": "embedding",
}

def initialize_models():
    load_user_modules()

def load_user_modules():
    config_path = os.path.join(WORK_DIR, "worker.json")
    if not os.path.exists(config_path):
        return
    with open(config_path, encoding="utf-8") as f:
        worker_config = json.load(f)
    jpyrust.config.update({
        "model": args.model,
        "conf": args.conf,
        "whisper_model": args.whisper_model,
        "device": DEVICE,
        "llm_model": worker_config.get("llm_model", ""),
        "llm_backend": worker_config.get("llm_backend", "transformers"),
        "embedding_model": worker_config.get("embedding_model", ""),
    })
    global LANE_THREADS
    LANE_THREADS = int(worker_config.get("threads", 1))
    extras_dir = os.path.join(os.path.dirname(os.path.abspath(__file__)), "extras")
    for extra in worker_config.get("extras", []):
        load_module_file(f"jpyrust_extra_{extra}", os.path.join(extras_dir, f"{extra}.py"))
    for module_dir in worker_config.get("module_dirs", []):
        if module_dir not in sys.path:
            sys.path.insert(0, module_dir)
        for module_file in sorted(glob.glob(os.path.join(module_dir, "*.py"))):
            load_module_file(os.path.splitext(os.path.basename(module_file))[0], module_file)
    for task_name, fn in jpyrust.registered_tasks().items():
        TASK_HANDLERS[task_name] = make_task_handler(fn, task_name)

def load_module_file(module_name, module_file):
    try:
        spec = importlib.util.spec_from_file_location(module_name, module_file)
        module = importlib.util.module_from_spec(spec)
        sys.modules[module_name] = module
        spec.loader.exec_module(module)
    except Exception as e:
        sys.modules.pop(module_name, None)
        print(f"[JPyRust-Worker] Failed to load {module_file}: {e}", file=sys.stderr, flush=True)

NPY_MAGIC = b"\x93NUMPY"

def npy_header(data):
    # BytesIO shares a bytes object but copies a memoryview, so give it only the header of an array in shared memory.
    if isinstance(data, bytes):
        return data
    size = 10 + struct.unpack_from("<H", data, 8)[0] if data[6] == 1 else 12 + struct.unpack_from("<I", data, 8)[0]
    return bytes(data[:size])

def decode_input(data):
    if bytes(data[:len(NPY_MAGIC)]) != NPY_MAGIC:
        return bytes(data)
    import numpy
    from numpy.lib import format as npy
    stream = io.BytesIO(npy_header(data))
    version = npy.read_magic(stream)
    read_header = npy.read_array_header_1_0 if version == (1, 0) else npy.read_array_header_2_0
    shape, fortran_order, dtype = read_header(stream)
    array = numpy.frombuffer(data, dtype=dtype, count=math.prod(shape), offset=stream.tell())
    return array.reshape(shape, order="F" if fortran_order else "C")

def encode_array(array):
    import numpy
    from numpy.lib import format as npy
    if array.dtype.hasobject:
        raise TypeError("arrays of Python objects cannot be returned; convert to a numeric dtype")
    if array.dtype.byteorder == ">":
        array = array.astype(array.dtype.newbyteorder("<"))
    if not array.flags.c_contiguous:
        array = array.copy(order="C")
    header = "{'descr': %r, 'fortran_order': False, 'shape': %r, }" % (npy.dtype_to_descr(array.dtype), array.shape)
    header += " " * (63 - (10 + len(header)) % 64) + "\n"
    return [NPY_MAGIC + b"\x01\x00" + struct.pack("<H", len(header)), header.encode("latin1"),
            array.reshape(-1).view(numpy.uint8)]

def to_output_parts(result):
    if result is None:
        return [b""]
    if isinstance(result, (bytes, bytearray, memoryview)):
        return [result]
    if isinstance(result, str):
        return [result.encode("utf-8")]
    numpy = sys.modules.get("numpy")
    if numpy is not None and isinstance(result, numpy.ndarray):
        return encode_array(result)
    if hasattr(result, "__arrow_c_stream__"):
        return [encode_arrow(result)]
    return [json.dumps(result, ensure_ascii=False).encode("utf-8")]

def encode_arrow(result):
    import pyarrow
    import pyarrow.ipc
    table = pyarrow.RecordBatchReader.from_stream(result).read_all()
    sink = pyarrow.BufferOutputStream()
    with pyarrow.ipc.new_stream(sink, table.schema) as writer:
        writer.write_table(table)
    return sink.getvalue()

def is_gpu_out_of_memory(e):
    torch = sys.modules.get("torch")
    if torch is not None:
        types = tuple(t for t in (getattr(torch, "OutOfMemoryError", None),
                                  getattr(getattr(torch, "cuda", None), "OutOfMemoryError", None))
                      if isinstance(t, type))
        if types and isinstance(e, types):
            return True
    return "MPS backend out of memory" in str(e)

def error_location(e):
    frames = [f for f in traceback.extract_tb(e.__traceback__) if f.filename != __file__][-5:]
    if not frames:
        return ""
    return " (" + " > ".join(f"{os.path.basename(f.filename)}:{f.lineno} in {f.name}" for f in frames) + ")"

def error_line(e):
    marker = "GPU_OOM " if is_gpu_out_of_memory(e) else ""
    return "ERROR " + marker + " ".join(f"{type(e).__name__}: {e}{error_location(e)}".split())

def is_stream(result):
    return isinstance(result, collections.abc.Iterator)

TRACEPARENT_ARG = "jpyrust-traceparent="
_opentelemetry = None

def split_traceparent(metadata):
    if metadata and metadata[0].startswith(TRACEPARENT_ARG):
        return metadata[0][len(TRACEPARENT_ARG):], metadata[1:]
    return None, metadata

@contextlib.contextmanager
def task_span(name, traceparent):
    # Java sends a W3C traceparent when the call is traced; with opentelemetry installed the task runs in a
    # server span under it, so spans the task creates join the caller's trace.
    global _opentelemetry
    if _opentelemetry is None:
        _opentelemetry = importlib.util.find_spec("opentelemetry") is not None
    if traceparent is None or not _opentelemetry:
        yield
        return
    from opentelemetry import propagate, trace
    parent = propagate.extract({"traceparent": traceparent})
    with trace.get_tracer("jpyrust").start_as_current_span(name, context=parent, kind=trace.SpanKind.SERVER,
                                                           attributes={"jpyrust.task": name}):
        yield

def make_task_handler(fn, name=None):
    name = name or fn.__name__.upper()

    def handle(request_id, raw_metadata):
        try:
            data, metadata, out_info = parse_input_protocol(request_id, raw_metadata)
            traceparent, metadata = split_traceparent(metadata)
            with task_span(name, traceparent):
                result = fn(decode_input(data), " ".join(metadata))
                if is_stream(result):
                    getattr(result, "close", lambda: None)()
                    raise TypeError("the task yields results; call it with callStream")
            written = write_output_data(request_id, to_output_parts(result), out_info)
            del result, data
            return f"DONE {written}{viewed_marker()}"
        except Exception as e:
            return error_line(e)

    def stream(request_id, raw_metadata):
        try:
            data, metadata, out_info = parse_input_protocol(request_id, raw_metadata)
            traceparent, metadata = split_traceparent(metadata)
            with task_span(name, traceparent):
                result = fn(decode_input(data), " ".join(metadata))
                chunks = result if is_stream(result) else iter([result])
                try:
                    for chunk in chunks:
                        emit(f"CHUNK {write_output_data(request_id, to_output_parts(chunk), out_info)}")
                        if (_lane.inbox.get() or "").strip().upper() != "NEXT":
                            break
                finally:
                    getattr(chunks, "close", lambda: None)()
            return "END"
        except Exception as e:
            return error_line(e)

    handle.stream = stream
    return handle

LANE_THREADS = 1
_lane = threading.local()
_output_lock = threading.Lock()

def emit(line):
    with _output_lock:
        print(f"@{_lane.id} {line}", flush=True)

def lane_shared_memory():
    if not hasattr(_lane, "shared_memory"):
        _lane.shared_memory = {}
    return _lane.shared_memory

def view_ref_input(name, size):
    # Every view a task makes of the input keeps this ctypes array alive, so the weak reference tells whether one is
    # left. memoryview.release() cannot: numpy holds the underlying buffer, not the memoryview it was given.
    owner = (ctypes.c_ubyte * size).from_buffer(attach_shared_memory(name).buf)
    _lane.ref_input = weakref.ref(owner)
    return memoryview(owner).cast("B").toreadonly()

def viewed_marker():
    # Tells Rust not to reuse the memory of a REF input that the task still has a view of.
    owner = getattr(_lane, "ref_input", None)
    _lane.ref_input = None
    return " VIEWED" if owner is not None and owner() is not None else ""

MAX_IDLE_MAPPINGS = 6

def can_stay_mapped(shm):
    # Mapping memory again costs a page fault per page, so keep what Rust may reuse. Unlinked memory is never reused.
    try:
        return os.fstat(shm._fd).st_nlink > 0
    except (AttributeError, OSError):
        return False

def attach_shared_memory(name):
    shared_memory = lane_shared_memory()
    if name not in shared_memory:
        shm = multiprocessing.shared_memory.SharedMemory(name=name)
        if sys.platform != "win32":
            from multiprocessing import resource_tracker
            resource_tracker.unregister(shm._name, "shared_memory")
        shared_memory[name] = shm
    return shared_memory[name]

def release_shared_memory(keep):
    shared_memory = lane_shared_memory()
    idle = [n for n in shared_memory if n not in keep]
    mapped = [n for n in idle if can_stay_mapped(shared_memory[n])]
    for name in [n for n in idle if n not in mapped] + mapped[:-MAX_IDLE_MAPPINGS]:
        detach(shared_memory.pop(name))

def detach(shm):
    try:
        shm.close()
    except BufferError:
        # A task kept a view of a REF input: the view now owns the mapping, which goes away with it.
        shm._buf = shm._mmap = None
        shm.close()

def parse_input_protocol(request_id, metadata):
    if len(metadata) >= 5 and metadata[0] == "REF":
        in_name, in_size, out_name, out_capacity = metadata[1], int(metadata[2]), metadata[3], int(metadata[4])
        release_shared_memory({in_name, out_name})
        return view_ref_input(in_name, in_size), metadata[5:], (out_name, out_capacity)
    if len(metadata) >= 5 and metadata[0] == "SHMEM":
        in_name, in_size, out_name, out_capacity = metadata[1], int(metadata[2]), metadata[3], int(metadata[4])
        release_shared_memory({in_name, out_name})
        for attempt in range(15):
            try:
                data = bytes(attach_shared_memory(in_name).buf[:in_size])
                return data, metadata[5:], (out_name, out_capacity)
            except Exception:
                time.sleep(0.05 + attempt * 0.01)
        raise RuntimeError("Input SHMEM read failed")

    input_path = os.path.join(WORK_DIR, f"input_{request_id}.dat")
    with open(input_path, "rb") as f:
        length_bytes = f.read(4)
        data_length = struct.unpack(">I", length_bytes)[0]
        data = f.read(data_length)
    return data, metadata, None

def write_output_data(request_id, parts, out_shm_info):
    views = [memoryview(part).cast("B") for part in parts]
    size = sum(view.nbytes for view in views)
    if out_shm_info and size <= out_shm_info[1]:
        try:
            buf = attach_shared_memory(out_shm_info[0]).buf
            position = 0
            for view in views:
                buf[position:position + view.nbytes] = view
                position += view.nbytes
            return str(size)
        except Exception:
            pass
    output_path = os.path.join(WORK_DIR, f"output_{request_id}.dat")
    with os.fdopen(os.open(output_path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "wb") as f:
        f.write(struct.pack(">I", size))
        for view in views:
            f.write(view)
    return f"{size} FILE" if out_shm_info else str(size)

def handle_status(request_id, raw_metadata):
    try:
        status = {
            "status": "UP",
            "uptime": int(time.time() - APP_START_TIME),
            "pid": os.getpid(),
            "device": DEVICE,
            "instance": args.instance_id
        }
        gpu = gpu_status()
        if gpu:
            status["gpu"] = gpu
        _, _, out_info = parse_input_protocol(request_id, raw_metadata)
        written = write_output_data(request_id, [json.dumps(status).encode('utf-8')], out_info)
        return f"DONE {written}"
    except Exception as e:
        return f"ERROR {e}"

TASK_HANDLERS = {
    "STATUS": handle_status,
}

def run_command(parts):
    cmd = parts[0].upper()
    if cmd not in ("EXECUTE", "STREAM") or len(parts) < 3:
        return
    task_type, req_id = parts[1].upper(), parts[2]
    handler = TASK_HANDLERS.get(task_type)
    if handler and cmd == "STREAM":
        streamer = getattr(handler, "stream", None)
        emit(streamer(req_id, parts[3:]) if streamer else f"ERROR Task {task_type} cannot be streamed")
    elif handler: emit(handler(req_id, parts[3:]))
    elif task_type in EXTRA_TASKS: emit(f"ERROR Task {task_type} requires extras(\"{EXTRA_TASKS[task_type]}\")")
    else: emit(f"ERROR Unknown task: {task_type}")

def lane_loop(lane_id, inbox):
    _lane.id = lane_id
    _lane.inbox = inbox
    while True:
        line = inbox.get()
        if line is None:
            break
        parts = line.split()
        if parts:
            run_command(parts)
    close_shared_memory()

class StdinInbox:
    def get(self):
        line = sys.stdin.readline()
        if not line:
            return None
        lane_id, _, command = line.strip().partition(" ")
        return command if lane_id.startswith("@") else lane_id


class SpinningStdinInbox:
    def __init__(self, spin_seconds):
        import select
        self._select = select.select
        self._spin = spin_seconds
        self._fd = sys.stdin.fileno()
        os.set_blocking(self._fd, False)
        self._pending = b""

    def _read_line(self):
        while True:
            newline = self._pending.find(b"\n")
            if newline >= 0:
                line, self._pending = self._pending[:newline], self._pending[newline + 1:]
                return line.decode("utf-8")
            deadline = time.perf_counter() + self._spin
            while True:
                try:
                    chunk = os.read(self._fd, 65536)
                    break
                except BlockingIOError:
                    if time.perf_counter() >= deadline:
                        self._select([self._fd], [], [])
            if not chunk:
                return None
            self._pending += chunk

    def get(self):
        line = self._read_line()
        if line is None:
            return None
        lane_id, _, command = line.strip().partition(" ")
        return command if lane_id.startswith("@") else lane_id


def single_lane_loop():
    _lane.id = "0"
    spin_us = int(os.environ.get("JPYRUST_WORKER_SPIN_US", "0") or 0)
    _lane.inbox = SpinningStdinInbox(spin_us / 1e6) if spin_us > 0 else StdinInbox()
    while True:
        line = _lane.inbox.get()
        if line is None or line.upper() == "EXIT":
            break
        parts = line.split()
        if parts:
            run_command(parts)
    close_shared_memory()

def close_shared_memory():
    for name in list(lane_shared_memory()):
        detach(lane_shared_memory().pop(name))

def daemon_loop():
    print("READY", flush=True)
    if LANE_THREADS == 1:
        single_lane_loop()
        return
    lanes = {}
    while True:
        line = sys.stdin.readline()
        if not line: break
        lane_id, _, command = line.strip().partition(" ")
        if command.upper() == "EXIT" or line.strip().upper() == "EXIT": break
        if not lane_id.startswith("@") or not command:
            continue
        if lane_id not in lanes:
            inbox = queue.Queue()
            thread = threading.Thread(target=lane_loop, args=(lane_id[1:], inbox), daemon=True)
            thread.start()
            lanes[lane_id] = (inbox, thread)
        lanes[lane_id][0].put(command)
    for inbox, _ in lanes.values():
        inbox.put(None)
    for _, thread in lanes.values():
        thread.join()

if __name__ == "__main__":
    initialize_models()
    daemon_loop()
