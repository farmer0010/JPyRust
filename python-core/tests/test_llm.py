import importlib.util
import os
import sys

import numpy
import pytest

pytest.importorskip("transformers")

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, ROOT)


def load_llm():
    spec = importlib.util.spec_from_file_location("jpyrust_extra_llm_test", os.path.join(ROOT, "extras", "llm.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class ByteTokenizer:
    def __init__(self, vocab):
        self.vocab = vocab

    def decode(self, ids, **kwargs):
        return b"".join(self.vocab[i] for i in ids).decode("utf-8", errors="replace")


def pieces(streamer, steps):
    for ids in steps:
        streamer.put(numpy.array([ids]))
    streamer.end()
    return list(streamer)


@pytest.fixture(scope="module")
def llm():
    return load_llm()


def test_tokens_without_spaces_arrive_one_by_one(llm):
    tokenizer = ByteTokenizer({0: b"Q:", 1: b"12", 2: b"34", 3: b"()", 4: b";"})
    streamer = llm.TokenStreamer(tokenizer, skip_prompt=True)
    assert pieces(streamer, [[0], [1], [2], [3], [4]]) == ["12", "34", "()", ";", ""]


def test_a_character_split_across_tokens_waits_until_it_is_whole(llm):
    word = "한".encode("utf-8")
    tokenizer = ByteTokenizer({0: b"p", 1: word[:2], 2: word[2:], 3: b"!"})
    streamer = llm.TokenStreamer(tokenizer, skip_prompt=True)
    assert pieces(streamer, [[0], [1], [2], [3]]) == ["한", "!", ""]


def test_a_newline_starts_a_fresh_cache(llm):
    tokenizer = ByteTokenizer({0: b"p", 1: b"a\n", 2: b"b"})
    streamer = llm.TokenStreamer(tokenizer, skip_prompt=True)
    streamer.put(numpy.array([[0]]))
    streamer.put(numpy.array([[1]]))
    assert streamer.token_cache == [] and streamer.print_len == 0
    streamer.put(numpy.array([[2]]))
    streamer.end()
    assert list(streamer) == ["a\n", "b", ""]


def test_the_prompt_is_emitted_when_not_skipped(llm):
    tokenizer = ByteTokenizer({0: b"p", 1: b"x"})
    streamer = llm.TokenStreamer(tokenizer, skip_prompt=False)
    assert pieces(streamer, [[0], [1]]) == ["p", "x", ""]


def test_stop_flag_ends_generation_once_set(llm):
    stop = llm.StopFlag()
    assert stop(None, None) is False
    stop.stopped = True
    assert stop(None, None) is True
