# Retrieval-augmented answers with local models

A Spring Boot app that answers questions from its own notes, with both models running inside JPyRust workers: the `embedding` extra turns notes and questions into vectors for a Spring AI `SimpleVectorStore`, and the `llm` extra writes the answer through `ChatClient` with a `QuestionAnswerAdvisor`. No inference server and no API key.

```bash
make native                                  # from the repository root, once
./gradlew :examples:rag:bootRun              # first start installs torch + transformers and downloads both models

curl -s 'localhost:8080/search?q=What%20Python%20version%20is%20the%20default%3F'
curl -s 'localhost:8080/ask?q=Which%20Python%20version%20does%20JPyRust%20download%20by%20default%3F'
curl -s -X POST localhost:8080/docs -H 'Content-Type: text/plain' \
  -d 'The JPyRust mascot is a crab named Ferris-Py who wears a blue scarf.'
curl -s 'localhost:8080/ask?q=What%20is%20the%20JPyRust%20mascot%3F'
```

```
[{"text":"JPyRust downloads CPython 3.12 by default; ...","score":0.547...}, ...]
JPyRust downloads CPython 3.12 by default.
The JPyRust mascot is a crab named Ferris-Py who wears a blue scarf.
```

* `GET /search` shows the two notes closest to the question and their cosine similarity. `POST /docs` adds a note; `GET /ask` retrieves the two closest notes and lets the chat model answer from them.
* `application.yml` sets `jpyrust.embedding-model` and `jpyrust.llm-model`, so the starter provides both the `EmbeddingModel` behind the vector store and the `ChatModel` behind `ChatClient` ([Spring AI](../../docs/API.md#spring-ai)).
* The advisor uses a short prompt (notes, then the question) instead of Spring AI's default one. With the default prompt the small local models refused to answer even when the note was retrieved.
* Measured on an Apple M5 with the notes above and four questions, three answerable from the notes and one not (who won the 1998 World Cup):

| Chat model | Answers from the notes | Question not in the notes | Time per answer |
| --- | --- | --- | --- |
| `Qwen/Qwen2.5-1.5B-Instruct` (default) | 3 of 3 | says the notes do not cover it | 0.6–1.9 s |
| `HuggingFaceTB/SmolLM2-360M-Instruct` | 3 of 3 | answers from its own memory, wrongly | 0.2–0.5 s |

* `SimpleVectorStore` keeps vectors in memory. Any Spring AI `VectorStore` (pgvector, Redis, Qdrant, ...) takes its place with the same `EmbeddingModel`.
