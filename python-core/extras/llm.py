import json
import threading

from transformers import AutoModelForCausalLM, AutoTokenizer, StoppingCriteria, StoppingCriteriaList, TextIteratorStreamer

from jpyrust import config, task

model = None
tokenizer = None
backend = config.get("llm_backend", "transformers")
load_error = "no model set; configure llmModel(...) or jpyrust.llm-model"
if config.get("llm_model"):
    try:
        if backend == "mlx":
            from mlx_lm import load

            model, tokenizer = load(config["llm_model"])
        else:
            import torch

            tokenizer = AutoTokenizer.from_pretrained(config["llm_model"])
            dtype = torch.float32 if config["device"] == "cpu" else torch.float16
            model = AutoModelForCausalLM.from_pretrained(config["llm_model"], torch_dtype=dtype)
            model = model.to(config["device"]).eval()
    except Exception as e:
        load_error = f"{config['llm_model']} failed to load: {type(e).__name__}: {e}"


class TokenStreamer(TextIteratorStreamer):
    # TextIteratorStreamer holds text back until a space, so output without spaces (numbers, code, CJK punctuation)
    # arrives in one late piece and a disconnected client goes unnoticed. This emits each token once it decodes to
    # whole characters.
    def put(self, value):
        if len(value.shape) > 1:
            value = value[0]
        if self.skip_prompt and self.next_tokens_are_prompt:
            self.next_tokens_are_prompt = False
            return
        self.token_cache.extend(value.tolist())
        text = self.tokenizer.decode(self.token_cache, **self.decode_kwargs)
        if text.endswith("�"):
            return
        printable = text[self.print_len:]
        if text.endswith("\n"):
            self.token_cache = []
            self.print_len = 0
        else:
            self.print_len = len(text)
        self.on_finalized_text(printable)


class StopFlag(StoppingCriteria):
    def __init__(self):
        self.stopped = False

    def __call__(self, input_ids, scores, **kwargs):
        return self.stopped


def parse_request(data):
    text = data.decode("utf-8") if isinstance(data, (bytes, bytearray)) else str(data)
    request = json.loads(text) if text.lstrip().startswith("{") else {"prompt": text}
    messages = request.get("messages") or [{"role": "user", "content": request.get("prompt", "")}]
    return messages, int(request.get("max_tokens", 256)), float(request.get("temperature", 0.0))


def encode(messages):
    if tokenizer.chat_template:
        return tokenizer.apply_chat_template(messages, add_generation_prompt=True, return_tensors="pt", return_dict=True)
    return tokenizer("\n".join(m["content"] for m in messages), return_tensors="pt")


def generate_mlx(messages, max_tokens, temperature):
    from mlx_lm import stream_generate
    from mlx_lm.sample_utils import make_sampler

    if tokenizer.chat_template:
        prompt = tokenizer.apply_chat_template(messages, add_generation_prompt=True)
    else:
        prompt = "\n".join(m["content"] for m in messages)
    # Generation runs in this generator, so closing the stream from Java stops it at the next token.
    for response in stream_generate(model, tokenizer, prompt, max_tokens=max_tokens,
                                    sampler=make_sampler(temp=temperature)):
        if response.text:
            yield response.text


@task("LLM")
def generate(data, args):
    if model is None:
        raise RuntimeError(f"LLM model not available: {load_error}")
    messages, max_tokens, temperature = parse_request(data)
    if backend == "mlx":
        yield from generate_mlx(messages, max_tokens, temperature)
        return
    streamer = TokenStreamer(tokenizer, skip_prompt=True, skip_special_tokens=True)
    stop = StopFlag()
    options = {"max_new_tokens": max_tokens, "do_sample": temperature > 0, "streamer": streamer,
               "stopping_criteria": StoppingCriteriaList([stop])}
    if temperature > 0:
        options["temperature"] = temperature
    errors = []

    def run():
        import torch

        try:
            with torch.no_grad():
                model.generate(**encode(messages).to(model.device), **options)
        except Exception as e:
            errors.append(e)
            streamer.end()

    thread = threading.Thread(target=run, daemon=True)
    thread.start()
    try:
        for piece in streamer:
            if piece:
                yield piece
    finally:
        # Closing the stream from Java stops generation at the next token.
        stop.stopped = True
        thread.join()
    if errors:
        raise errors[0]
