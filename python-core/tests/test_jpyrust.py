import os
import sys
import types
import warnings

import numpy
import pytest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import jpyrust  # noqa: E402


class FakeTensor:
    def __init__(self, array, device="cpu", dtype=None):
        self.array, self.device, self.dtype = array, device, dtype

    def to(self, device=None, dtype=None):
        return FakeTensor(self.array, device or self.device, dtype)


def from_numpy(array):
    if not array.flags.writeable:
        warnings.warn("The given NumPy array is not writable, and PyTorch does not support non-writable tensors.")
    return FakeTensor(array)


@pytest.fixture
def torch(monkeypatch):
    fake = types.ModuleType("torch")
    fake.from_numpy = from_numpy
    monkeypatch.setitem(sys.modules, "torch", fake)
    monkeypatch.setattr(jpyrust, "config", {})
    return fake


def read_only(values):
    array = numpy.array(values, dtype=numpy.float32)
    array.flags.writeable = False
    return array


def test_gpu_upload_shares_the_read_only_input_without_a_warning(torch):
    jpyrust.config["device"] = "mps"
    array = read_only([1, 2, 3])
    with warnings.catch_warnings():
        warnings.simplefilter("error")
        tensor = jpyrust.to_device(array, dtype="float16")
    assert (tensor.device, tensor.dtype) == ("mps", "float16")
    assert numpy.shares_memory(tensor.array, array)


def test_cpu_tensor_gets_a_writable_copy_of_a_read_only_input(torch):
    array = read_only([1, 2])
    with warnings.catch_warnings():
        warnings.simplefilter("error")
        tensor = jpyrust.to_device(array)
    assert tensor.device == "cpu"
    assert tensor.array.flags.writeable and not numpy.shares_memory(tensor.array, array)

    writable = numpy.zeros(2, dtype=numpy.float32)
    assert jpyrust.to_device(writable).array is writable


def test_device_argument_overrides_the_detected_device(torch):
    jpyrust.config["device"] = "cpu"
    assert jpyrust.to_device([[1.0, 2.0]], device="cuda").device == "cuda"
