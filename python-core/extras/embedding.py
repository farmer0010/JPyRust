import json

import numpy
from transformers import AutoModel, AutoTokenizer

from jpyrust import config, task

model = None
tokenizer = None
load_error = "no model set; configure embeddingModel(...) or jpyrust.embedding-model"
if config.get("embedding_model"):
    try:
        tokenizer = AutoTokenizer.from_pretrained(config["embedding_model"])
        model = AutoModel.from_pretrained(config["embedding_model"]).to(config["device"]).eval()
    except Exception as e:
        load_error = f"{config['embedding_model']} failed to load: {type(e).__name__}: {e}"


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
    mask = batch["attention_mask"].cpu().numpy()[..., None].astype(numpy.float32)
    vectors = (hidden * mask).sum(axis=1) / numpy.maximum(mask.sum(axis=1), 1e-9)
    norms = numpy.maximum(numpy.linalg.norm(vectors, axis=1, keepdims=True), 1e-12)
    return (vectors / norms).astype(numpy.float32)
