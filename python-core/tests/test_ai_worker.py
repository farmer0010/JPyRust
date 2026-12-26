import importlib.util
import glob
import io
import json
import os
import re
import struct
import subprocess
import sys
import time

import pytest

WORKER_PATH = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "ai_worker.py")


@pytest.fixture
def worker(tmp_path, monkeypatch):
    monkeypatch.setattr(sys, "argv", ["ai_worker.py", "--work-dir", str(tmp_path)])
    spec = importlib.util.spec_from_file_location("ai_worker_under_test", WORKER_PATH)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def write_input_file(work_dir, request_id, payload):
    with open(os.path.join(work_dir, f"input_{request_id}.dat"), "wb") as f:
        f.write(struct.pack(">I", len(payload)))
        f.write(payload)


def read_output_file(work_dir, request_id):
    with open(os.path.join(work_dir, f"output_{request_id}.dat"), "rb") as f:
        length = struct.unpack(">I", f.read(4))[0]
        return f.read(length)


def test_file_protocol_round_trip(worker, tmp_path):
    write_input_file(tmp_path, "req1", b"hello")
    data, metadata, out_info = worker.parse_input_protocol("req1", ["TEXT"])
    assert data == b"hello"
    assert metadata == ["TEXT"]
    assert out_info is None

    written = worker.write_output_data("req1", [b"result"], None)
    assert written == "6"
    assert read_output_file(tmp_path, "req1") == b"result"


def test_output_larger_than_shared_memory_falls_back_to_file(worker, tmp_path):
    assert worker.write_output_data("req2", [b"x" * 5, b"x" * 6], ("unused_shm", 10)) == "11 FILE"
    assert read_output_file(tmp_path, "req2") == b"x" * 11


def test_shared_memory_round_trip_through_daemon(tmp_path, module_dir):
    from multiprocessing import shared_memory
    work_dir = tmp_path / "work"
    work_dir.mkdir()
    shm_in = shared_memory.SharedMemory(create=True, size=4096)
    shm_out = shared_memory.SharedMemory(create=True, size=8)
    proc = start_daemon(work_dir, module_dir)
    try:
        assert lane_line(proc) == "READY"
        shm_in.buf[:2] = b"hi"
        proc.stdin.write(f"@0 EXECUTE SHOUT r1 SHMEM {shm_in.name} 2 {shm_out.name} 8\n")
        proc.stdin.flush()
        assert lane_line(proc) == "DONE 2"
        assert bytes(shm_out.buf[:2]) == b"HI"

        shm_in.buf[:10] = b"abcdefghij"
        proc.stdin.write(f"@0 EXECUTE SHOUT r2 SHMEM {shm_in.name} 10 {shm_out.name} 8\n")
        proc.stdin.flush()
        assert lane_line(proc) == "DONE 10 FILE"
        assert read_output_file(work_dir, "r2") == b"ABCDEFGHIJ"
        stop(proc)
        assert "leaked shared_memory" not in proc.stderr.read()
    finally:
        if proc.poll() is None:
            proc.kill()
        shm_in.close(); shm_in.unlink(); shm_out.close(); shm_out.unlink()


REF_TASKS = """
from jpyrust import task

KEPT = []


@task("KEEP")
def keep(data, args):
    KEPT.append(data)
    return data


@task("READ_ONLY")
def read_only(data, args):
    return {"writeable": bool(data.flags.writeable)}
"""


def test_ref_input_is_read_only_and_kept_views_are_reported(tmp_path):
    numpy = pytest.importorskip("numpy")
    from multiprocessing import shared_memory
    modules = tmp_path / "ref_tasks"
    modules.mkdir()
    (modules / "ref_tasks.py").write_text(REF_TASKS)
    work_dir = tmp_path / "work"
    work_dir.mkdir()
    stream = io.BytesIO()
    numpy.save(stream, numpy.arange(4, dtype=numpy.float32))
    payload = stream.getvalue()
    shm_in = shared_memory.SharedMemory(create=True, size=4096)
    shm_out = shared_memory.SharedMemory(create=True, size=4096)
    proc = start_daemon(work_dir, modules)
    try:
        assert proc.stdout.readline().strip() == "READY"
        shm_in.buf[:len(payload)] = payload
        proc.stdin.write(f"@0 EXECUTE READ_ONLY r1 REF {shm_in.name} {len(payload)} {shm_out.name} 4096\n")
        proc.stdin.flush()
        reply = proc.stdout.readline().split()
        assert reply[:2] == ["@0", "DONE"] and len(reply) == 3
        assert json.loads(bytes(shm_out.buf[:int(reply[2])])) == {"writeable": False}

        proc.stdin.write(f"@0 EXECUTE KEEP r2 REF {shm_in.name} {len(payload)} {shm_out.name} 4096\n")
        proc.stdin.flush()
        reply = proc.stdout.readline().split()
        assert reply[1] == "DONE" and reply[-1] == "VIEWED"
        assert numpy.load(io.BytesIO(bytes(shm_out.buf[:int(reply[2])]))).tolist() == [0, 1, 2, 3]
    finally:
        stop(proc)
        for shm in (shm_in, shm_out):
            shm.close()
            shm.unlink()


def test_daemon_status_round_trip(tmp_path):
    proc = subprocess.Popen(
        [sys.executable, WORKER_PATH, "--daemon", "--work-dir", str(tmp_path), "--instance-id", "pytest"],
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        text=True,
    )
    try:
        assert lane_line(proc) == "READY"

        write_input_file(tmp_path, "req3", b"")
        proc.stdin.write("@0 EXECUTE STATUS req3 NONE\n")
        proc.stdin.flush()
        response = lane_line(proc)
        assert response.startswith("DONE ")

        status = json.loads(read_output_file(tmp_path, "req3"))
        assert status["status"] == "UP"
        assert status["instance"] == "pytest"

        proc.stdin.write("@0 EXECUTE NOPE req4\n")
        proc.stdin.flush()
        assert lane_line(proc) == "ERROR Unknown task: NOPE"

        proc.stdin.write("EXIT\n")
        proc.stdin.flush()
        assert proc.wait(timeout=10) == 0
    finally:
        if proc.poll() is None:
            proc.kill()


USER_MODULE = '''
from jpyrust import task


@task("ECHO")
def echo(data, args):
    return {"text": data.decode("utf-8"), "args": args}


@task
def shout(data, args):
    return data.decode("utf-8").upper()


@task("BOOM")
def boom(data, args):
    raise ValueError("bad\\ninput")
'''


def start_daemon(work_dir, module_dir=None, prelude="", extras=(), llm_model="", threads=1):
    with open(os.path.join(work_dir, "worker.json"), "w", encoding="utf-8") as f:
        json.dump({"extras": list(extras), "module_dirs": [str(module_dir)] if module_dir else [],
                   "llm_model": llm_model, "threads": threads}, f)
    script = (
        prelude
        + "import runpy, sys\n"
        + f"sys.argv = [{WORKER_PATH!r}, '--daemon', '--work-dir', {str(work_dir)!r}]\n"
        + f"runpy.run_path({WORKER_PATH!r}, run_name='__main__')\n"
    )
    return subprocess.Popen(
        [sys.executable, "-c", script],
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )


def execute(proc, work_dir, task, request_id, payload, args=""):
    write_input_file(work_dir, request_id, payload)
    proc.stdin.write(f"@0 EXECUTE {task} {request_id} {args}\n")
    proc.stdin.flush()
    return lane_line(proc)


def stop(proc):
    proc.stdin.write("EXIT\n")
    proc.stdin.flush()
    assert proc.wait(timeout=10) == 0


@pytest.fixture
def module_dir(tmp_path):
    path = tmp_path / "modules"
    path.mkdir()
    (path / "user_tasks.py").write_text(USER_MODULE, encoding="utf-8")
    (path / "broken.py").write_text("raise RuntimeError('broken on import')\n", encoding="utf-8")
    return path


def test_registered_tasks_run_through_daemon(tmp_path, module_dir):
    work_dir = tmp_path / "work"
    work_dir.mkdir()
    proc = start_daemon(work_dir, module_dir)
    try:
        assert lane_line(proc) == "READY"

        assert execute(proc, work_dir, "ECHO", "r1", "안녕".encode("utf-8"), "a b").startswith("DONE ")
        assert json.loads(read_output_file(work_dir, "r1")) == {"text": "안녕", "args": "a b"}

        assert execute(proc, work_dir, "shout", "r2", b"hi").startswith("DONE ")
        assert read_output_file(work_dir, "r2") == b"HI"

        assert execute(proc, work_dir, "BOOM", "r3", b"") == "ERROR ValueError: bad input (user_tasks.py:17 in boom)"

        stop(proc)
        assert "broken.py" in proc.stderr.read()
    finally:
        if proc.poll() is None:
            proc.kill()


SLEEPY_MODULE = '''
import threading
import time
from jpyrust import task


@task("SLEEPY")
def sleepy(data, args):
    time.sleep(0.5)
    return threading.current_thread().name
'''


def test_lanes_run_at_the_same_time_and_answer_with_their_lane(tmp_path):
    work_dir = tmp_path / "work"
    work_dir.mkdir()
    modules = tmp_path / "sleepy"
    modules.mkdir()
    (modules / "sleepy_tasks.py").write_text(SLEEPY_MODULE, encoding="utf-8")
    proc = start_daemon(work_dir, modules, threads=3)
    try:
        assert lane_line(proc) == "READY"
        for lane, request_id in ((0, "a"), (1, "b"), (2, "c")):
            write_input_file(work_dir, request_id, b"")
            proc.stdin.write(f"@{lane} EXECUTE SLEEPY {request_id}\n")
        proc.stdin.flush()
        started = time.monotonic()
        answers = sorted(proc.stdout.readline().strip() for _ in range(3))
        elapsed = time.monotonic() - started

        assert [answer.split(" ", 1)[0] for answer in answers] == ["@0", "@1", "@2"]
        assert all(answer.split(" ", 1)[1].startswith("DONE ") for answer in answers)
        assert elapsed < 1.2
        assert len({read_output_file(work_dir, r) for r in ("a", "b", "c")}) == 3
        stop(proc)
    finally:
        if proc.poll() is None:
            proc.kill()


def test_daemon_starts_without_numpy_or_cv2(tmp_path, module_dir):
    work_dir = tmp_path / "work"
    work_dir.mkdir()
    proc = start_daemon(work_dir, module_dir, prelude="import sys\nsys.modules['numpy'] = None\nsys.modules['cv2'] = None\n")
    try:
        assert lane_line(proc) == "READY"
        assert execute(proc, work_dir, "SHOUT", "r1", b"ok").startswith("DONE ")
        assert read_output_file(work_dir, "r1") == b"OK"
        stop(proc)
    finally:
        if proc.poll() is None:
            proc.kill()


FAKE_ULTRALYTICS = '''import sys, types
fake = types.ModuleType("ultralytics")
class Vec(list):
    def tolist(self):
        return list(self)
class Box:
    xyxy = [Vec([10.0, 20.0, 110.0, 220.0])]
    cls = [0]
    conf = [0.9]
class Result:
    names = {0: "bus"}
    boxes = [Box()]
class YOLO:
    def __init__(self, path):
        pass
    def to(self, device):
        pass
    def __call__(self, image, conf, verbose):
        return [Result()]
fake.YOLO = YOLO
sys.modules["ultralytics"] = fake
'''


def test_extra_tasks_need_their_extra(tmp_path):
    proc = start_daemon(tmp_path)
    try:
        assert lane_line(proc) == "READY"
        assert execute(proc, tmp_path, "YOLO", "r1", b"") == 'ERROR Task YOLO requires extras("vision")'
        assert execute(proc, tmp_path, "WHISPER", "r2", b"") == 'ERROR Task WHISPER requires extras("audio")'
        stop(proc)
    finally:
        if proc.poll() is None:
            proc.kill()


def test_vision_extra_registers_edge_detect(tmp_path):
    proc = start_daemon(tmp_path, prelude=FAKE_ULTRALYTICS, extras=["vision"])
    try:
        assert lane_line(proc) == "READY"
        pixels = bytes([0, 0, 0, 255, 255, 255] * 8)
        assert execute(proc, tmp_path, "EDGE_DETECT", "r1", pixels, "4 4 3").startswith("DONE ")
        assert read_output_file(tmp_path, "r1")[:2] == b"\xff\xd8"
        assert execute(proc, tmp_path, "YOLO", "r2", b"not an image").startswith(
            "ERROR ValueError: Failed to decode image (vision.py:")

        import cv2
        import numpy as np
        _, png = cv2.imencode(".png", np.zeros((640, 1280, 3), dtype=np.uint8))
        assert execute(proc, tmp_path, "YOLO", "r3", png.tobytes()).startswith("DONE ")
        detections = json.loads(read_output_file(tmp_path, "r3"))["detections"]
        assert detections == [{"bbox": [20.0, 40.0, 200.0, 400.0], "label": "bus", "score": 0.9}]
        stop(proc)
    finally:
        if proc.poll() is None:
            proc.kill()


ARRAY_MODULE = '''
import numpy
from jpyrust import task


@task("SCALE")
def scale(data, args):
    return data * float(args)


@task("DESCRIBE")
def describe(data, args):
    return {"type": type(data).__name__, "dtype": str(data.dtype), "shape": list(data.shape)}
'''


@pytest.mark.parametrize("array", [
    __import__("numpy").arange(6, dtype="float32").reshape(2, 3),
    __import__("numpy").array([[1, 2], [3, 4]], dtype=">i4").T,
    __import__("numpy").array(7.5),
    __import__("numpy").zeros((0, 3), dtype="uint8"),
    __import__("numpy").array([True, False]),
])
def test_arrays_round_trip_through_npy(worker, array):
    import io
    import numpy
    encoded = b"".join(bytes(part) for part in worker.encode_array(array))
    assert encoded.startswith(b"\x93NUMPY")
    assert (10 + int.from_bytes(encoded[8:10], "little")) % 64 == 0
    loaded = numpy.load(io.BytesIO(encoded))
    numpy.testing.assert_array_equal(loaded, array)
    decoded = worker.decode_input(encoded)
    numpy.testing.assert_array_equal(decoded, array)
    assert decoded.dtype.byteorder in "<|=" and decoded.shape == array.shape


@pytest.mark.parametrize("kind", ["pandas", "polars", "pyarrow"])
def test_dataframes_are_sent_as_arrow_streams(worker, kind):
    pyarrow = pytest.importorskip("pyarrow")
    import pyarrow.ipc
    columns = {"id": [1, 2, 3], "name": ["a", "b", "é"], "score": [0.5, 1.5, None]}
    if kind == "pandas":
        frame = pytest.importorskip("pandas").DataFrame(columns)
    elif kind == "polars":
        frame = pytest.importorskip("polars").DataFrame(columns)
    else:
        frame = pyarrow.table(columns)
    parts = worker.to_output_parts(frame)
    table = pyarrow.ipc.open_stream(b"".join(bytes(part) for part in parts)).read_all()
    assert table.column_names == ["id", "name", "score"]
    assert table.column("name").to_pylist() == ["a", "b", "é"]
    assert table.column("score").to_pylist()[:2] == [0.5, 1.5]
    assert table.num_rows == 3


def test_npy_written_by_numpy_is_decoded_without_copy(worker):
    import io
    import numpy
    stream = io.BytesIO()
    numpy.save(stream, numpy.arange(4, dtype="float64"))
    data = stream.getvalue()
    decoded = worker.decode_input(data)
    assert decoded.base is not None and not decoded.flags.writeable
    numpy.testing.assert_array_equal(decoded, [0, 1, 2, 3])
    assert worker.decode_input(b"plain bytes") == b"plain bytes"


def test_object_arrays_are_rejected(worker):
    import numpy
    with pytest.raises(TypeError):
        worker.encode_array(numpy.array([{"a": 1}], dtype=object))


def test_array_tasks_through_daemon(tmp_path):
    import io
    import numpy
    module_path = tmp_path / "array_modules"
    module_path.mkdir()
    (module_path / "array_tasks.py").write_text(ARRAY_MODULE, encoding="utf-8")
    work_dir = tmp_path / "work"
    work_dir.mkdir()
    stream = io.BytesIO()
    numpy.save(stream, numpy.arange(6, dtype="float32").reshape(3, 2))
    proc = start_daemon(work_dir, module_path)
    try:
        assert lane_line(proc) == "READY"
        assert execute(proc, work_dir, "SCALE", "a1", stream.getvalue(), "2").startswith("DONE ")
        result = numpy.load(io.BytesIO(read_output_file(work_dir, "a1")))
        numpy.testing.assert_array_equal(result, numpy.arange(6, dtype="float32").reshape(3, 2) * 2)
        assert result.dtype == numpy.float32
        assert execute(proc, work_dir, "DESCRIBE", "a2", stream.getvalue()).startswith("DONE ")
        assert json.loads(read_output_file(work_dir, "a2")) == {"type": "ndarray", "dtype": "float32", "shape": [3, 2]}
        stop(proc)
    finally:
        if proc.poll() is None:
            proc.kill()


STREAM_MODULE = '''
import os
from jpyrust import task


@task("COUNT")
def count(data, args):
    try:
        for i in range(int(args)):
            yield f"tick {i}"
    finally:
        open(os.path.join(os.path.dirname(__file__), "closed.txt"), "w").write("closed")


@task("HALFWAY")
def halfway(data, args):
    yield "first"
    raise RuntimeError("broke halfway")


@task("PLAIN")
def plain(data, args):
    return data.upper()
'''


def read_line(proc):
    return lane_line(proc)


def lane_line(proc):
    line = proc.stdout.readline().strip()
    return line[3:] if line.startswith("@0 ") else line


def test_streaming_through_daemon(tmp_path):
    module_path = tmp_path / "stream_modules"
    module_path.mkdir()
    (module_path / "stream_tasks.py").write_text(STREAM_MODULE, encoding="utf-8")
    work_dir = tmp_path / "work"
    work_dir.mkdir()
    proc = start_daemon(work_dir, module_path)
    try:
        assert read_line(proc) == "READY"

        write_input_file(work_dir, "s1", b"")
        proc.stdin.write("@0 STREAM COUNT s1 3\n")
        proc.stdin.flush()
        chunks = []
        while True:
            line = read_line(proc)
            if line == "END":
                break
            assert line.startswith("CHUNK ")
            chunks.append(read_output_file(work_dir, "s1"))
            proc.stdin.write("@0 NEXT\n")
            proc.stdin.flush()
        assert chunks == [b"tick 0", b"tick 1", b"tick 2"]

        (module_path / "closed.txt").unlink()
        write_input_file(work_dir, "s2", b"")
        proc.stdin.write("@0 STREAM COUNT s2 1000000\n")
        proc.stdin.flush()
        assert read_line(proc).startswith("CHUNK ")
        proc.stdin.write("@0 CANCEL\n")
        proc.stdin.flush()
        assert read_line(proc) == "END"
        assert (module_path / "closed.txt").read_text() == "closed"

        write_input_file(work_dir, "s3", b"")
        proc.stdin.write("@0 STREAM HALFWAY s3\n")
        proc.stdin.flush()
        assert read_line(proc).startswith("CHUNK ")
        proc.stdin.write("@0 NEXT\n")
        proc.stdin.flush()
        assert read_line(proc) == "ERROR RuntimeError: broke halfway (stream_tasks.py:18 in halfway)"

        write_input_file(work_dir, "s4", b"abc")
        proc.stdin.write("@0 STREAM PLAIN s4\n")
        proc.stdin.flush()
        assert read_line(proc) == "CHUNK 3"
        assert read_output_file(work_dir, "s4") == b"ABC"
        proc.stdin.write("@0 NEXT\n")
        proc.stdin.flush()
        assert read_line(proc) == "END"

        assert execute(proc, work_dir, "COUNT", "s5", b"", "2") == \
            "ERROR TypeError: the task yields results; call it with callStream"
        assert execute(proc, work_dir, "PLAIN", "s6", b"ok").startswith("DONE ")

        write_input_file(work_dir, "s7", b"")
        proc.stdin.write("@0 STREAM STATUS s7 NONE\n")
        proc.stdin.flush()
        assert read_line(proc) == "ERROR Task STATUS cannot be streamed"
        stop(proc)
    finally:
        if proc.poll() is None:
            proc.kill()


FAKE_TRANSFORMERS = '''import queue, sys, time, types
torch = types.ModuleType("torch")
torch.float16, torch.float32 = "float16", "float32"
torch.cuda = types.SimpleNamespace(is_available=lambda: False)
torch.backends = types.SimpleNamespace(mps=types.SimpleNamespace(is_available=lambda: False))
class NoGrad:
    def __enter__(self):
        pass
    def __exit__(self, *exc):
        pass
torch.no_grad = NoGrad
sys.modules["torch"] = torch
fake = types.ModuleType("transformers")
class Batch(dict):
    def to(self, device):
        return self
class Tokenizer:
    chat_template = "chat"
    @classmethod
    def from_pretrained(cls, name):
        if name == "missing":
            raise OSError("no such model")
        return cls()
    def apply_chat_template(self, messages, **kwargs):
        return Batch(text=messages[-1]["content"])
class Model:
    device = "cpu"
    @classmethod
    def from_pretrained(cls, name, dtype):
        return cls()
    def to(self, device):
        return self
    def eval(self):
        return self
    def generate(self, text, streamer, max_new_tokens, stopping_criteria, **options):
        if text == "fail":
            raise RuntimeError("generation broke")
        for i in range(max_new_tokens):
            if any(stop(None, None) for stop in stopping_criteria):
                break
            streamer.on_finalized_text(f"{text}{i} ")
            time.sleep(0.001)
        streamer.end()
class Streamer:
    def __init__(self, tokenizer, **kwargs):
        self.queue = queue.Queue()
    def on_finalized_text(self, text):
        self.queue.put(text)
    def end(self):
        self.queue.put(None)
    def __iter__(self):
        while (item := self.queue.get()) is not None:
            yield item
fake.AutoTokenizer, fake.AutoModelForCausalLM, fake.TextIteratorStreamer = Tokenizer, Model, Streamer
fake.StoppingCriteria, fake.StoppingCriteriaList = object, list
sys.modules["transformers"] = fake
'''


def stream(proc, work_dir, task, request_id, payload, cancel_after=None):
    write_input_file(work_dir, request_id, payload)
    proc.stdin.write(f"@0 STREAM {task} {request_id}\n")
    proc.stdin.flush()
    chunks = []
    while True:
        line = read_line(proc)
        if not line.startswith("CHUNK "):
            return chunks, line
        chunks.append(read_output_file(work_dir, request_id).decode("utf-8"))
        proc.stdin.write("@0 CANCEL\n" if len(chunks) == cancel_after else "@0 NEXT\n")
        proc.stdin.flush()


def test_llm_extra_streams_tokens_and_stops_when_cancelled(tmp_path):
    proc = start_daemon(tmp_path, prelude=FAKE_TRANSFORMERS, extras=["llm"], llm_model="tiny")
    try:
        assert read_line(proc) == "READY"
        assert stream(proc, tmp_path, "LLM", "l1", b"hi")[0][:2] == ["hi0 ", "hi1 "]
        request = json.dumps({"messages": [{"role": "user", "content": "w"}], "max_tokens": 3}).encode()
        assert stream(proc, tmp_path, "LLM", "l2", request) == (["w0 ", "w1 ", "w2 "], "END")

        started = time.monotonic()
        long = json.dumps({"prompt": "x", "max_tokens": 1000000}).encode()
        assert stream(proc, tmp_path, "LLM", "l3", long, cancel_after=1) == (["x0 "], "END")
        assert time.monotonic() - started < 10

        chunks, line = stream(proc, tmp_path, "LLM", "l4", b"fail")
        assert chunks == [] and line.startswith("ERROR RuntimeError: generation broke (llm.py:")
        stop(proc)
    finally:
        if proc.poll() is None:
            proc.kill()


@pytest.mark.parametrize("llm_model, reason", [
    ("", "no model set; configure llmModel(...) or jpyrust.llm-model"),
    ("missing", "missing failed to load: OSError: no such model"),
])
def test_llm_extra_reports_why_the_model_is_unavailable(tmp_path, llm_model, reason):
    proc = start_daemon(tmp_path, prelude=FAKE_TRANSFORMERS, extras=["llm"], llm_model=llm_model)
    try:
        assert read_line(proc) == "READY"
        chunks, line = stream(proc, tmp_path, "LLM", "l1", b"hi")
        assert chunks == [] and line.startswith(f"ERROR RuntimeError: LLM model not available: {reason} (llm.py:")
        stop(proc)
    finally:
        if proc.poll() is None:
            proc.kill()


def test_llm_task_needs_the_llm_extra(tmp_path):
    proc = start_daemon(tmp_path)
    try:
        assert read_line(proc) == "READY"
        assert execute(proc, tmp_path, "LLM", "r1", b"") == 'ERROR Task LLM requires extras("llm")'
        stop(proc)
    finally:
        if proc.poll() is None:
            proc.kill()


def test_traceparent_is_taken_off_the_args(tmp_path, module_dir):
    work_dir = tmp_path / "work"
    work_dir.mkdir()
    proc = start_daemon(work_dir, module_dir)
    try:
        assert read_line(proc) == "READY"
        traceparent = "jpyrust-traceparent=00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"
        assert execute(proc, work_dir, "ECHO", "t1", b"hi", f"{traceparent} a b").startswith("DONE ")
        assert json.loads(read_output_file(work_dir, "t1")) == {"text": "hi", "args": "a b"}
        assert execute(proc, work_dir, "ECHO", "t2", b"hi", traceparent).startswith("DONE ")
        assert json.loads(read_output_file(work_dir, "t2")) == {"text": "hi", "args": ""}
        stop(proc)
    finally:
        if proc.poll() is None:
            proc.kill()


def fake_torch(monkeypatch, cuda_type=False):
    import types
    torch = types.ModuleType("torch")
    torch.OutOfMemoryError = type("OutOfMemoryError", (RuntimeError,), {})
    torch.cuda = types.SimpleNamespace(OutOfMemoryError=torch.OutOfMemoryError if not cuda_type
                                       else type("OutOfMemoryError", (RuntimeError,), {}))
    monkeypatch.setitem(sys.modules, "torch", torch)
    return torch


def test_torch_out_of_memory_is_marked(worker, monkeypatch):
    torch = fake_torch(monkeypatch)
    line = worker.error_line(torch.OutOfMemoryError("CUDA out of memory. Tried to allocate 2.00 GiB"))
    assert line == "ERROR GPU_OOM OutOfMemoryError: CUDA out of memory. Tried to allocate 2.00 GiB"


def test_torch_cuda_out_of_memory_is_marked_whatever_the_message(worker, monkeypatch):
    torch = fake_torch(monkeypatch, cuda_type=True)
    assert worker.error_line(torch.cuda.OutOfMemoryError("allocator gave up")).startswith("ERROR GPU_OOM ")


def test_mps_out_of_memory_runtime_error_is_marked(worker, monkeypatch):
    fake_torch(monkeypatch)
    line = worker.error_line(RuntimeError("MPS backend out of memory (MPS allocated: 32.00 MB)"))
    assert line.startswith("ERROR GPU_OOM RuntimeError: MPS backend out of memory")


def test_other_errors_are_not_marked(worker, monkeypatch):
    fake_torch(monkeypatch)
    assert worker.error_line(MemoryError("out of memory")) == "ERROR MemoryError: out of memory"
    assert worker.error_line(RuntimeError("CUDA error: device-side assert")) == "ERROR RuntimeError: CUDA error: device-side assert"


def test_out_of_memory_named_class_without_torch_is_not_marked(worker, monkeypatch):
    monkeypatch.delitem(sys.modules, "torch", raising=False)
    error = type("OutOfMemoryError", (RuntimeError,), {})("CUDA out of memory.")
    assert worker.error_line(error) == "ERROR OutOfMemoryError: CUDA out of memory."


FAKE_EMBEDDING = '''import sys, types
import numpy
torch = types.ModuleType("torch")
torch.cuda = types.SimpleNamespace(is_available=lambda: False)
torch.backends = types.SimpleNamespace(mps=types.SimpleNamespace(is_available=lambda: False))
class NoGrad:
    def __enter__(self):
        pass
    def __exit__(self, *exc):
        pass
torch.no_grad = NoGrad
sys.modules["torch"] = torch
class Tensor:
    def __init__(self, array):
        self.array = array
    def float(self):
        return self
    def cpu(self):
        return self
    def numpy(self):
        return self.array
class Batch(dict):
    def to(self, device):
        return self
class Tokenizer:
    @classmethod
    def from_pretrained(cls, name):
        if name == "missing":
            raise OSError("no such model")
        return cls()
    def __call__(self, texts, padding, truncation, return_tensors):
        width = max(len(t.split()) for t in texts)
        return Batch(attention_mask=Tensor(numpy.array([[1] * len(t.split()) + [0] * (width - len(t.split())) for t in texts])))
class Model:
    device = "cpu"
    config = types.SimpleNamespace(hidden_size=2)
    @classmethod
    def from_pretrained(cls, name):
        return cls()
    def to(self, device):
        return self
    def eval(self):
        return self
    def __call__(self, attention_mask):
        mask = attention_mask.array[..., None]
        return types.SimpleNamespace(last_hidden_state=Tensor(numpy.where(mask == 1, [3.0, 4.0], [100.0, -100.0])))
fake = types.ModuleType("transformers")
fake.AutoTokenizer, fake.AutoModel = Tokenizer, Model
sys.modules["transformers"] = fake
'''


def start_embedding_daemon(work_dir, embedding_model):
    with open(os.path.join(work_dir, "worker.json"), "w", encoding="utf-8") as f:
        json.dump({"extras": ["embedding"], "module_dirs": [], "embedding_model": embedding_model}, f)
    script = (
        FAKE_EMBEDDING
        + "import runpy, sys\n"
        + f"sys.argv = [{WORKER_PATH!r}, '--daemon', '--work-dir', {str(work_dir)!r}]\n"
        + f"runpy.run_path({WORKER_PATH!r}, run_name='__main__')\n"
    )
    return subprocess.Popen([sys.executable, "-c", script], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, text=True)


def load_npy(work_dir, request_id):
    import io

    import numpy

    return numpy.load(io.BytesIO(read_output_file(work_dir, request_id)))


def test_embedding_extra_returns_unit_vectors_pooled_over_real_tokens(tmp_path):
    import numpy

    proc = start_embedding_daemon(tmp_path, "tiny")
    try:
        assert read_line(proc) == "READY"
        assert execute(proc, tmp_path, "EMBED", "e1", json.dumps(["a b c", "d"]).encode()).startswith("DONE ")
        vectors = load_npy(tmp_path, "e1")
        assert vectors.dtype == numpy.float32 and vectors.shape == (2, 2)
        assert numpy.allclose(vectors, [[0.6, 0.8], [0.6, 0.8]])

        assert execute(proc, tmp_path, "EMBED", "e2", b"plain text").startswith("DONE ")
        assert load_npy(tmp_path, "e2").shape == (1, 2)

        assert execute(proc, tmp_path, "EMBED", "e3", b"[]").startswith("DONE ")
        assert load_npy(tmp_path, "e3").shape == (0, 2)
        stop(proc)
    finally:
        if proc.poll() is None:
            proc.kill()


@pytest.mark.parametrize("embedding_model, reason", [
    ("", "no model set; configure embeddingModel(...) or jpyrust.embedding-model"),
    ("missing", "missing failed to load: OSError: no such model"),
])
def test_embedding_extra_reports_why_the_model_is_unavailable(tmp_path, embedding_model, reason):
    proc = start_embedding_daemon(tmp_path, embedding_model)
    try:
        assert read_line(proc) == "READY"
        assert execute(proc, tmp_path, "EMBED", "e1", b'["x"]').startswith(
            f"ERROR RuntimeError: Embedding model not available: {reason}")
        stop(proc)
    finally:
        if proc.poll() is None:
            proc.kill()


def test_requirement_files_pin_a_shared_package_to_one_version():
    root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    files = [os.path.join(root, "requirements.txt")] + sorted(glob.glob(os.path.join(root, "python-core", "extras", "*.txt")))
    pins = {}
    for path in files:
        with open(path, encoding="utf-8") as f:
            for line in f:
                name, sep, version = line.split("#")[0].strip().partition("==")
                if sep:
                    pins.setdefault(name.lower().replace("_", "-"), {})[os.path.basename(path)] = version
    assert {name: found for name, found in pins.items() if len(set(found.values())) > 1} == {}


def test_error_line_names_the_frames_that_raised(worker):
    def parse(text):
        return int(text)

    def score(text):
        return parse(text)

    try:
        score("x")
    except ValueError as e:
        line = worker.error_line(e)
    assert re.fullmatch(r"ERROR ValueError: invalid literal for int\(\) with base 10: 'x' \(test_ai_worker\.py:\d+ in "
                        r"test_error_line_names_the_frames_that_raised > test_ai_worker\.py:\d+ in score > "
                        r"test_ai_worker\.py:\d+ in parse\)", line), line


def test_error_line_keeps_the_last_five_frames(worker):
    def deep(n):
        if n == 0:
            raise RuntimeError("deep")
        deep(n - 1)

    try:
        deep(8)
    except RuntimeError as e:
        line = worker.error_line(e)
    assert line.count(" in deep") == 5 and " in test_error_line_keeps" not in line, line


def test_spinning_inbox_joins_split_lines_and_waits_past_the_spin(worker, monkeypatch):
    import threading

    read_end, write_end = os.pipe()
    monkeypatch.setattr(sys, "stdin", os.fdopen(read_end, "r"))
    inbox = worker.SpinningStdinInbox(50e-6)
    os.write(write_end, b"@0 EXECUTE A 1 x\n@0 EXEC")

    def finish():
        time.sleep(0.1)
        os.write(write_end, b"UTE B 2 y\n")
        time.sleep(0.1)
        os.close(write_end)

    threading.Thread(target=finish).start()
    assert inbox.get() == "EXECUTE A 1 x"
    assert inbox.get() == "EXECUTE B 2 y"
    assert inbox.get() is None
