import json
import os

import numpy
from transformers import AutoModel, AutoTokenizer

from jpyrust import config, task


def pooling_mode(name):
    try:
        if os.path.isdir(name):
            path = os.path.join(name, "1_Pooling", "config.json")
        else:
            from huggingface_hub import hf_hub_download

            path = hf_hub_download(name, "1_Pooling/config.json")
        with open(path, encoding="utf-8") as f:
            settings = json.load(f)
    except Exception:
        return "mean"
    if settings.get("pooling_mode_cls_token"):
        return "cls"
    if settings.get("pooling_mode_lasttoken"):
        return "lasttoken"
    return "mean"


model = None
tokenizer = None
pooling = "mean"
load_error = "no model set; configure embeddingModel(...) or jpyrust.embedding-model"
if config.get("embedding_model"):
    try:
        tokenizer = AutoTokenizer.from_pretrained(config["embedding_model"])
        model = AutoModel.from_pretrained(config["embedding_model"]).to(config["device"]).eval()
        pooling = pooling_mode(config["embedding_model"])
    except Exception as e:
        load_error = f"{config['embedding_model']} failed to load: {type(e).__name__}: {e}"


def pool(hidden, mask):
    if pooling == "cls":
        return hidden[:, 0]
    if pooling == "lasttoken":
        last = mask.shape[1] - 1 - numpy.argmax(mask[:, ::-1], axis=1)
        return hidden[numpy.arange(len(hidden)), last]
    weights = mask[..., None].astype(numpy.float32)
    return (hidden * weights).sum(axis=1) / numpy.maximum(weights.sum(axis=1), 1e-9)


def parse_texts(data):
    text = data.decode("utf-8") if isinstance(data, (bytes, bytearray)) else str(data)
    return json.loads(text) if text.lstrip().startswith("[") else [text]


@task("EMBED")
def embed(data, args):
    if model is None:
        raise RuntimeError(f"Embedding model not available: {load_error}")
    texts = parse_texts(data)
    if not texts:
        return numpy.zeros((0, model.config.hidden_size), dtype=numpy.float32)
    import torch

    batch = tokenizer(texts, padding=True, truncation=True, return_tensors="pt").to(model.device)
    with torch.no_grad():
        hidden = model(**batch).last_hidden_state.float().cpu().numpy()
    vectors = pool(hidden, batch["attention_mask"].cpu().numpy())
    norms = numpy.maximum(numpy.linalg.norm(vectors, axis=1, keepdims=True), 1e-12)
    return (vectors / norms).astype(numpy.float32)
