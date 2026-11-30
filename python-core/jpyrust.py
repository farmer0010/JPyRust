_tasks = {}
config = {}


def task(name=None):
    if callable(name):
        return task()(name)

    def register(fn):
        _tasks[(name or fn.__name__).upper()] = fn
        return fn

    return register


def registered_tasks():
    return dict(_tasks)


def to_device(array, dtype=None, device=None):
    import warnings

    import numpy
    import torch

    device = device or config.get("device", "cpu")
    array = numpy.asarray(array)
    if device == "cpu":
        tensor = torch.from_numpy(array if array.flags.writeable else array.copy())
        return tensor if dtype is None else tensor.to(dtype)
    # Task inputs are read-only views over the received bytes. The tensor is only read while it is copied to the
    # device, so it can share that memory instead of copying it on the host first.
    with warnings.catch_warnings():
        warnings.filterwarnings("ignore", message="The given NumPy array is not writable")
        return torch.from_numpy(array).to(device=device, dtype=dtype)
