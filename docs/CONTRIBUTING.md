# Contributing to JPyRust

Thanks for helping out. Issues and pull requests in English or Korean are both welcome.

## Repository layout

| Directory | What it is |
| --- | --- |
| `rust-bridge/` | JNI native library (`cdylib`): spawns the Python daemon, creates shared memory, relays tasks |
| `java-api/` | The published Java library (`JPyRustBridge`, `com.jpyrust.internal`) and bundled native binaries |
| `python-core/` | `ai_worker.py` (the daemon) and its tests |
| `demo-web/` | Spring Boot demo app that uses `java-api` |
| `test-fixtures/`, `baseline/` | Inputs and recorded outputs for manual YOLO/Whisper regression checks |

## Prerequisites

- JDK 17
- Rust (stable)
- [`uv`](https://docs.astral.sh/uv/) on macOS/Linux to create the `.venv` that `make python-test` uses (the library itself does not need it)
- Python 3.11 for the Python tests

## Build and test

Run the same checks CI runs before opening a PR. On macOS/Linux, `make check` runs all of them (it creates `.venv` with `uv` on first use). The commands it wraps:

```bash
# Rust
cd rust-bridge
cargo build --release
cargo clippy --all-targets -- -D warnings
cargo test
cd ..

# Java
./gradlew :java-api:test :demo-web:compileJava

# Python
uv venv --python 3.11 .venv
uv pip install --python .venv numpy opencv-python-headless pytest
.venv/bin/python -m pytest python-core/tests
```

To try a Rust change from Java locally, run `make native`. It builds `rust-bridge` and copies the result over the bundled file for your platform under `java-api/src/main/resources/natives/<os>-<arch>/`. Restore it with `git checkout -- java-api/src/main/resources/natives` before committing.

Other targets: `make jar` builds the library JAR, and `make provision-test` provisions Python from scratch into a temp directory and checks that the daemon answers (slow: it installs torch).

The soak test makes many calls with failures, worker crashes and abandoned streams mixed in, then closes the bridge under load, and fails if file descriptors, heap, worker memory, Python processes, shared memory or temp files grow. It runs weekly and on pull requests that change the bridge (`.github/workflows/soak.yml`). To run it locally (100,000 calls take about 15 s on an Apple M5):

```bash
JPYRUST_PROVISION_TEST=true JPYRUST_SOAK_TEST=true JPYRUST_SOAK_CALLS=100000 \
  ./gradlew :java-api:test --tests com.jpyrust.SoakTest --rerun
```

`make` isn't available on Windows by default; use the commands above directly.

After changing `requirements.txt`, `python-core/extras/*.txt` or the Python version, re-check YOLO/Whisper output against `baseline/` as described in [`test-fixtures/README.md`](../test-fixtures/README.md).

## Pull requests

- Branch from `main`.
- Use a Conventional Commits prefix in the title: `feat:`, `fix:`, `docs:`, `test:`, `chore:`.
- Add tests for new functionality and bug fixes in the same pull request, using the suites listed under [Build and test](#build-and-test).
- Add an entry under **Unreleased** in both `docs/CHANGELOG.md` and `docs/CHANGELOG_KR.md` for user-visible changes. Mark behavior changes explicitly.
- Do not commit locally built native binaries in a feature PR. Bundled binaries are replaced from CI artifacts in a separate PR.
- Line endings are LF, enforced by `.gitattributes` (`.bat`/`.cmd`/`.ps1` stay CRLF).
- Bump the version in `gradle.properties` and `rust-bridge/Cargo.toml` together; CI fails if they differ.
- After changing `rust-bridge/Cargo.lock`, run `make notices` and commit `docs/THIRD_PARTY_NOTICES.md`.
- CI must pass.

## Reporting security issues

Do not open a public issue. See [SECURITY.md](SECURITY.md).
