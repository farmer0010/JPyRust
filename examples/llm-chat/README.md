# LLM chat over Server-Sent Events

A Spring Boot endpoint that streams a chat model's answer as Server-Sent Events, with the model running inside a JPyRust worker instead of a separate inference server. `application.yml` turns on the `llm` extra and picks the model; the controller relays `callStream("LLM", ...)` one event per generated piece.

```bash
make native                                  # from the repository root, once
./gradlew :examples:llm-chat:bootRun         # first start installs torch + transformers and downloads the model

curl -sN -X POST localhost:8080/chat -H 'Content-Type: text/plain' \
  -d '{"messages": [{"role": "user", "content": "What is the capital of France?"}], "max_tokens": 64}'
curl -sN -X POST localhost:8080/chat -H 'Content-Type: text/plain' -d 'Write a haiku about Java.'
```

```
data: The

data:  capital

data:  of
...
```

* The body is a prompt, or JSON with `messages` or `prompt`, `max_tokens` (default 256) and `temperature` (default 0). See [LLM extra](../../docs/API.md#llm-extra).
* A piece that contains line breaks is sent as several `data:` lines, which SSE clients (`EventSource`) join back with `\n`.
* When the client disconnects, the next send fails, the stream is closed and the model stops generating, so an abandoned request does not keep the worker busy. The endpoint uses `ResponseBodyEmitter` because Spring Framework 7 ignores `flush()` on a `StreamingResponseBody`, which would hold every event until the answer is complete.
* The model runs on CUDA, Apple Silicon (MPS) or CPU, whichever the worker detects. `HuggingFaceTB/SmolLM2-360M-Instruct` is small enough for a laptop; set `jpyrust.llm-model` to a larger model, and `jpyrust.workers` (or `jpyrust.devices`) to serve several requests at once at that many copies of the model.

On an Apple M5 the first piece arrives about 0.1 s after the request once the worker is warm, then one piece about every 60 ms.
