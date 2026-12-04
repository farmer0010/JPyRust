import os
import sys
import time
import types

from jpyrust import task


@task("ECHO")
def echo(data, args):
    return data


@task("PID")
def pid(data, args):
    return str(os.getpid())


@task("COUNT")
def count(data, args):
    for i in range(int(data)):
        yield str(i)


@task("FAIL")
def fail(data, args):
    raise ValueError("bad input")


@task("SLEEP")
def sleep(data, args):
    time.sleep(float(data))
    return "woke up"


@task("CRASH")
def crash(data, args):
    os._exit(3)


@task("GPU_OOM")
def gpu_oom(data, args):
    torch = types.ModuleType("torch")
    torch.OutOfMemoryError = type("OutOfMemoryError", (RuntimeError,), {})
    sys.modules["torch"] = torch
    raise torch.OutOfMemoryError("CUDA out of memory. Tried to allocate 2.00 GiB")
