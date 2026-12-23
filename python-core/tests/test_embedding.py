import importlib.util
import json
import os
import sys
import types

import numpy
import pytest

pytest.importorskip("transformers")

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


@pytest.fixture
def embedding(monkeypatch):
    jpyrust = types.ModuleType("jpyrust")
    jpyrust.config = {}
    jpyrust.task = lambda name: (lambda fn: fn)
    monkeypatch.setitem(sys.modules, "jpyrust", jpyrust)
    spec = importlib.util.spec_from_file_location("jpyrust_extra_embedding_test", os.path.join(ROOT, "extras", "embedding.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def model_dir(tmp_path, settings):
    os.makedirs(tmp_path / "1_Pooling")
    (tmp_path / "1_Pooling" / "config.json").write_text(json.dumps(settings))
    return str(tmp_path)


@pytest.mark.parametrize("settings, mode", [
    ({"pooling_mode_mean_tokens": True}, "mean"),
    ({"pooling_mode_cls_token": True, "pooling_mode_mean_tokens": False}, "cls"),
    ({"pooling_mode_lasttoken": True, "include_prompt": True}, "lasttoken"),
])
def test_pooling_follows_the_sentence_transformers_config(embedding, tmp_path, settings, mode):
    assert embedding.pooling_mode(model_dir(tmp_path, settings)) == mode


def test_a_model_without_a_pooling_config_uses_mean(embedding, tmp_path):
    assert embedding.pooling_mode(str(tmp_path)) == "mean"


HIDDEN = numpy.array([[[1.0, 0.0], [3.0, 0.0], [9.0, 9.0]],
                      [[0.0, 2.0], [0.0, 4.0], [0.0, 6.0]]])


def test_mean_skips_padding(embedding):
    embedding.pooling = "mean"
    assert numpy.allclose(embedding.pool(HIDDEN, numpy.array([[1, 1, 0], [1, 1, 1]])), [[2.0, 0.0], [0.0, 4.0]])


def test_cls_takes_the_first_token(embedding):
    embedding.pooling = "cls"
    assert numpy.allclose(embedding.pool(HIDDEN, numpy.array([[1, 1, 0], [1, 1, 1]])), [[1.0, 0.0], [0.0, 2.0]])


@pytest.mark.parametrize("mask, expected", [
    ([[1, 1, 0], [1, 1, 1]], [[3.0, 0.0], [0.0, 6.0]]),
    ([[0, 1, 1], [1, 1, 1]], [[9.0, 9.0], [0.0, 6.0]]),
])
def test_lasttoken_takes_the_last_real_token_with_either_padding_side(embedding, mask, expected):
    embedding.pooling = "lasttoken"
    assert numpy.allclose(embedding.pool(HIDDEN, numpy.array(mask)), expected)
