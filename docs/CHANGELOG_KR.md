# 변경 이력

* **Unreleased**
    * **Deprecated:** 작업별 메서드 `processImage`, `processAudio`, `processEdgeDetection`, `processNlp`, `processRegression`, `sendTask`, `runPythonRaw`와 모델 경로를 받는 `initialize` 오버로드, 공개 `log(level, message)` 콜백을 `@Deprecated(since = "4.6.0", forRemoval = true)`로 표시했고 5.0에서 제거합니다. 모두 대체 방법이 있으며 대부분 `call(task, input, args)`입니다. [4.6.0에서 deprecated된 API](COMPATIBILITY.md#deprecated-in-460)를 보세요. 내장 작업과 extras는 그대로 남습니다. `doctor`와 `setup`은 이제 `statusIfIdle()`로 워커 상태를 묻습니다.

* **v4.5.0**
    * **테스트:** GraalVM native image 스모크 테스트에 `LOG` 단계를 넣었습니다. 작업이 stderr에 쓴 줄이 `com.jpyrust` 로거에 도착해야 하므로, Rust가 자기 스레드에서 `JPyRustBridge.log`를 부르는 경로가 native image에서 실행됩니다. native-image 에이전트도 이 JNI 메서드를 기록하게 되어, native-image feature가 등록을 빠뜨리면 CI가 실패합니다.
    * **기능:** `-Djpyrust.python-mirror=<url>`(또는 `JPYRUST_PYTHON_MIRROR`)로 GitHub에 닿지 않는 네트워크에서 python-build-standalone 릴리스의 미러(`<mirror>/<release>/<file>` 구조)에서 CPython을 받습니다. SHA-256은 그대로 검사하므로 미러가 파일을 바꿔치기할 수 없습니다.
    * **수정:** 같은 인스턴스를 설치하거나 같은 CPython을 내려받는 브리지가 동시에 돌아도 서로의 venv나 다운로드를 망가뜨리지 않습니다. 인스턴스 디렉터리와 `~/.jpyrust/cache`의 `.lock` 파일로 스레드와 프로세스 사이에서 차례를 지키고, 나중 것은 기다린다고 로그를 남긴 뒤 설치된 것을 그대로 씁니다.

* **v4.4.0**
    * **기능:** `FakeTaskCalls`는 단위 테스트용 메모리 내 `TaskCalls`입니다. `on`, `onText`, `onStream`으로 작업마다 Java 핸들러를 등록해 코드나 `TaskCalls.proxy(...)`에 넘기고, `calls()`로 들어온 호출을 확인합니다. Python 워커를 띄우지 않습니다.
    * **동작 변경:** 워커의 stderr를 더 이상 JVM 프로세스가 물려받지 않습니다. Python이 거기 쓰는 줄(`print(..., file=sys.stderr)`, `logging`, 경고, traceback, import에 실패한 모듈)은 `com.jpyrust` 로거가 WARNING으로 `[<instanceId>] [python] <줄>` 형태로 남깁니다. 그래서 SLF4J/Logback과 JSON 로그 파이프라인을 우회하지 않고 거칩니다.
    * **기능:** `queueTimeout(Duration)`(스타터: `jpyrust.queue-timeout`)으로 워커가 모두 바쁠 때 호출이 빈 워커를 기다리는 시간을 제한합니다. 시간을 넘기면 무한정 기다리지 않고 새 `WorkerBusyException`으로 실패합니다. 기본값은 지금처럼 기다립니다.
    * **기능:** `workerStats()`가 워커를 점유하지 않고 워커 슬롯 수, 쉬는 슬롯 수, 기다리는 호출 수, 지금까지의 워커 크래시·타임아웃 횟수를 돌려줍니다. `statusIfIdle()`은 쉬는 워커가 있을 때만 `STATUS`를 보냅니다. 스타터는 이 값을 게이지 `jpyrust.workers`(`state=idle|busy`), `jpyrust.calls.waiting`과 카운터 `jpyrust.worker.failures`로 내보냅니다.
    * **동작 변경:** Actuator 헬스 체크가 더 이상 워커를 기다리지 않습니다. 워커가 모두 바쁘면 `all workers busy`로 보고하고 UP을 유지하므로, 부하가 걸렸을 뿐인 파드를 liveness probe가 재시작하지 않습니다. 상세 정보에 `workers`, `idle`, `waiting`, `failures`가 들어갑니다.
    * **개선:** 첫 실행 프로비저닝에서 venv 생성이나 `pip install`이 실패하면 예외 끝에 명령 출력의 마지막 20줄(없는 wheel, 프록시나 인덱스 오류)이 붙습니다. 전에는 "pip install failed"만 나왔습니다. 프로비저닝 단계(venv 생성, 패키지 설치, pip의 `Collecting` 줄, 완료)도 INFO로 남겨서 오래 걸리는 첫 실행이 멈춘 것처럼 보이지 않습니다.
    * **개선:** 번들 네이티브 라이브러리를 찾지 못하면 감지한 플랫폼과 `os.name`, `os.arch`를 알려 주고, 지원 플랫폼 목록을 보여 주거나 Maven Central JAR에는 있지만 JitPack과 소스 빌드에는 커밋된 것만 들어 있다고 안내합니다. 이 메시지가 중첩된 원인이 아니라 예외의 첫 줄에 나옵니다.
    * **개선:** Spring Boot 스타터가 `spring-configuration-metadata.json`을 포함해서 IDE가 `jpyrust.*` 속성을 자동완성하고 검사합니다.
    * **문서:** 가이드에 컨테이너와 Kubernetes 절을 추가했습니다. 임의 UID(OpenShift)를 위한 `user.home` 고정, init 컨테이너로 JPyRust 홈을 채우는 읽기 전용 루트 파일 시스템, `/dev/shm` 크기, `queue-timeout`과 함께 쓰는 readiness probe, 워커당 용량 산정을 다룹니다. 각 구성은 Docker에서 실행해 확인했습니다.

* **v4.3.0**
    * **기능:** `remoteCompression(true)`(스타터: `jpyrust.remote-compression`)가 `remote(...)` 호출의 데이터를 양방향으로 Deflater의 가장 빠른 단계로 압축합니다. 앞 64KB가 90% 아래로 줄지 않는 데이터는 그대로 보냅니다. 10Mbit/s로 제한한 SSH 터널에서 1MB JSON이 3.2배, 8비트 이미지가 1.3배 빨리 돌아왔고, 계산에서 나온 float32 배열은 1~5% 안에서 그대로였습니다. 빠른 회선에서는 더 느려지므로 기본값은 꺼짐입니다. 압축하는 클라이언트는 이 버전 이상의 에이전트가 필요하고, 끈 클라이언트는 이전 에이전트에도 그대로 연결됩니다.

* **v4.2.1**
    * **테스트:** `.npy` 퍼즈 테스트가 Jazzer의 `FuzzedDataProvider`를 받습니다. OpenSSF Scorecard가 Java 퍼징으로 인식하는 형태이고, 파서에는 전과 같은 바이트가 들어갑니다.
    * **테스트:** Rust 브리지의 `DONE`/`CHUNK` 응답 파서에 임의의 워커 출력을 넣는 `cargo-fuzz` 타깃(`rust-bridge/fuzz`, `worker_reply`)을 더했습니다. 워커 출력 리더와 같은 방식으로 줄을 나누고 디코딩하며, 주간 Fuzz 워크플로가 5분씩 돌립니다.

* **v4.2.0**
    * **기능:** `callAll(task, inputs, args)`가 입력 목록에 작업을 돌리고 결과를 순서대로 돌려줍니다. `remote(...)`에서는 목록 전체가 한 번의 왕복으로 에이전트에 갔다 오고, 에이전트가 워커들에 나눠 돌립니다. 네트워크 지연이 5ms일 때 16바이트 호출 100번이 757~775ms에서 13~18ms로 줄었습니다. 로컬에서는 `callAsync`처럼 워커들에 나눠 돌립니다.
    * **수정:** `remote(...)`로 설정한 브리지에서 `callAsync`(그리고 `Batcher`)가 `NullPointerException`을 던졌고, `close()`가 그 브리지의 비동기 스레드를 남겨 두었습니다.
    * **문서:** BENCHMARKS.md에 GPU 서버 가이드를 SSH 터널로 Linux 컨테이너에 따라 해 본 측정을 넣었습니다(`benchmarks/jrm-e2`). 16바이트 호출이 0.36ms, 네트워크 지연을 5ms 더하면 7.9ms였고, 4MB 배열에 다섯 번 호출할 때 `put`/`callRef`가 매번 배열을 보내는 것보다 4~6배, 지연이 있을 때 1.7~1.8배 빨랐습니다.

* **v4.1.2**
    * **수정:** `NDArray.fromNpy`(원격 에이전트에서 받은 결과를 읽을 때도 씀)가 잘못된 헤더에 모두 `JPyRustException`을 던집니다. 숫자가 아닌 shape는 `NumberFormatException`을, 12바이트보다 짧은 버전 2 헤더는 `IndexOutOfBoundsException`을 그대로 냈고, 음수 차원은 받아들였으며, 원소 수가 64비트를 넘는 shape는 값이 돌아 크기 검사를 통과할 수 있었습니다. 새 Jazzer 퍼즈 테스트가 찾았고, 이 테스트는 매주 워크플로에서 5분씩 돕니다.
    * **의존성:** `vision` extra는 ultralytics 8.4.250 대신 8.4.254를 고정합니다. 라이브러리가 컴파일에 쓰는 OpenTelemetry API는 1.69.1이고(애플리케이션은 여전히 자기 것을 씁니다), 예제는 Spring Boot 4.2.1과 Spring AI 2.1.1을 씁니다.

* **v4.1.1**
    * **수정:** 에이전트가 연결을 닫지 않은 채 응답을 멈추면(서버 전원이 꺼지거나 SSH 터널이 멈춘 경우) 원격 호출과 스트림이 영원히 기다리던 문제를 고쳤습니다. 이제 브리지의 작업 시간 제한에 5초를 더한 시간이 지나면 `WorkerTimeoutException`으로 실패합니다. 원격 연결은 TCP keepalive도 켭니다.
    * **보안:** Dockerfile의 베이스 이미지를 digest로 고정하고(Dependabot이 갱신), CI는 Python 테스트 의존성을 `python-core/tests/requirements.txt`에서 `--require-hashes`로 설치합니다. SECURITY.md에서 비공개 보고 양식으로 바로 연결합니다.
    * **문서:** 가이드에 GPU 서버에서 워커를 돌리는 과정을 넣었습니다. 파일에 보관한 토큰으로 에이전트를 tmux나 systemd로 띄우는 법, keepalive 옵션을 넣은 SSH 터널, 클라이언트와 Spring Boot 설정, 자주 나는 오류의 뜻을 다룹니다.

* **v4.1.0**
    * **기능(실험):** 워커를 다른 머신에서 돌릴 수 있습니다. GPU 서버에서 `java -jar jpyrust.jar agent`가 Python을 준비하고 토큰과 함께 127.0.0.1:7070에서 워커를 제공하며, `remote("127.0.0.1:7070", token)`을 설정한 브리지는 호출을 그쪽으로 보냅니다. 암호화는 SSH 터널이 맡습니다. `call`과 `callStream`이 같은 예외와 함께 동작하고, 스트림을 일찍 닫으면 에이전트에서도 멈춥니다. `put`과 `callRef`는 배열을 에이전트에 남겨 두므로 이어지는 호출은 입력과 `fetch`로 읽는 만큼만 보내며, 클라이언트의 연결이 모두 끊기면 에이전트가 해제합니다. Spring Boot 스타터는 `jpyrust.remote`, `jpyrust.remote-token`, `jpyrust.spin-wait`을 받습니다. 루프백에서 16바이트 호출이 34.8µs였습니다. [Remote workers](API.md#remote-workers-experimental) 참고.
    * **기능:** `put`과 `callRef`가 256MB가 아니라 2GB까지의 배열을 받습니다(Linux에서는 `/dev/shm` 여유 공간의 절반까지). 256MB가 넘는 결과가 한 번 나오면 그 워커의 다음 `callRef`는 파일 대신 그 크기의 공유 메모리에 씁니다. Apple M5에서 300MB 배열 호출이 184ms에서 140~147ms로 줄었습니다. 256MB가 넘는 버퍼는 재사용하려고 남겨 두지 않고 close할 때 해제합니다.
    * **기능:** `spinWait(Duration)`(`jpyrust.spin-wait-micros`)을 켜면 호출 스레드, 브리지의 읽기 스레드, 워커가 잠들기 전에 그 시간 동안 다음 메시지를 계속 확인합니다. Apple M5에서 50µs로 켜면 16바이트 호출 p50이 11.9µs에서 7.5µs로 줄었고, 한가한 브리지는 여전히 CPU를 쓰지 않습니다. 기본은 꺼짐이고, Linux·macOS에서 `threads(1)`일 때만 동작합니다. [Spin waiting](API.md#spin-waiting) 참고.
    * **보안:** GitHub 릴리스마다 JAR, 네이티브 라이브러리, SBOM에 대한 서명된 SLSA 빌드 출처 증명(`jpyrust-<version>.intoto.jsonl`)이 붙습니다. 태그 빌드에서 `actions/attest-build-provenance`가 만들며, 내려받은 파일은 `gh attestation verify <파일> -R farmer0010/JPyRust`로 확인합니다([SECURITY.md](SECURITY.md)).
    * **문서:** BENCHMARKS.md에 Apple M5에서 10ms 간격으로 부르면 연달아 부를 때보다 약 10배 느리다는 측정을 넣었습니다(16바이트 p50 13.9µs → 144µs). 다른 머신의 워커를 위한 첫 측정도 넣었습니다. TCP 에이전트를 루프백으로 거치면 16바이트 27.1µs, 1MB 186.4µs(p50)입니다(`benchmarks/jrm-e1`, 공개 API 없는 실험).

* **v4.0.0**
    * **호환성 변경:** 기본 Python이 CPython 3.11에서 3.12로 바뀝니다(`pythonVersion`, `jpyrust.python-version`). 업그레이드 뒤 첫 `initialize()`에서 인스턴스마다 3.12를 내려받고 venv를 다시 만들며, 작업 코드는 3.12에서 돕니다. 3.12에서는 `distutils`, `imp`, `asynchat`, `asyncore`, `smtpd`가 빠졌습니다. 3.11을 계속 쓰려면 `pythonVersion("3.11")`을 설정하세요. 3.11도 같은 고정 버전으로 계속 지원합니다. [4.0.0으로 옮기기](COMPATIBILITY.md#migrating-to-400)를 보세요.
    * **기능(실험):** `put(NDArray)`와 `callRef(task, ArrayRef, args)`가 배열을 호출 사이에 공유 메모리에 남겨 두고 `ArrayRef`를 돌려줍니다. 이어지는 호출은 배열을 매번 복사하지 않고 핸들만 넘깁니다. 모든 워커가 같은 메모리를 읽고 워커가 재시작돼도 남으며, `fetch`로 전체나 일부를 Java로 복사합니다. 배열 하나는 256MB까지이고 API는 바뀔 수 있습니다.
    * **수정:** Linux와 macOS에서 `kill -9`나 OOM으로 강제 종료된 JVM의 공유 메모리가 재부팅까지 남지 않습니다. 브리지가 시작할 때마다 `~/.jpyrust/shm/<pid>`를 보고 이미 끝난 프로세스의 세그먼트를 지웁니다(#175).
    * **보안:** GitHub 릴리스마다 Java API와 번들 네이티브 라이브러리에 들어간 Rust 크레이트의 CycloneDX SBOM을 첨부합니다. SECURITY.md에 대응 목표(7일 안에 접수 답변, 확인된 high·critical 문제는 30일 안에 패치)를 적었고, OpenSSF Scorecard 워크플로가 저장소 점수를 게시해 README 배지로 보여 줍니다.
    * **문서:** BENCHMARKS.md에 16바이트 호출의 시간 분해를 추가했습니다. Apple M5에서 11.4µs 중 5.4µs가 워커가 잠들었다 깨어나는 시간, 1.4µs가 파이프 전송, 2~3µs가 워커 디스패치, 1.4~2.5µs가 JNI와 Rust 브리지입니다. `benchmarks/latency_breakdown.py`로 재현할 수 있습니다.

* **v3.5.1**
    * **수정:** `embedding` extra가 항상 평균을 내는 대신 모델의 sentence-transformers 설정대로 pooling합니다(`bge`는 첫 토큰, `Qwen3-Embedding`은 마지막 토큰). 평균을 쓰면 같은 텍스트에 대해 sentence-transformers 벡터와의 코사인 유사도가 `bge-small-en-v1.5`는 0.95, `Qwen3-Embedding-0.6B`는 0.75에 그쳤고, 이제 시험한 세 모델 모두 같은 벡터를 냅니다.
    * **문서:** README의 "무엇을 고를지"에 ONNX Runtime for Java가 더 맞는 경우를 추가했습니다. ONNX로 내보낼 수 있는 모델의 추론이고 앞뒤 코드를 Java로 쉽게 쓸 수 있을 때입니다.
    * **문서:** [`examples/rag`](../examples/rag)는 검색 증강으로 자체 노트에서 질문에 답합니다. `embedding` extra가 Spring AI `SimpleVectorStore`를 채우고, `llm` extra가 `QuestionAnswerAdvisor`를 단 `ChatClient`로 답하며, 두 모델 모두 워커에서 돕니다.

* **v3.5.0**
    * **기능:** `extras("embedding")`과 `embeddingModel(...)`로 `EMBED` 작업을 추가했습니다. 텍스트 JSON 배열을 길이 1로 정규화한 문장 임베딩(sentence-transformers 계열의 mean pooling)의 float32 `NDArray`로 바꿉니다. Spring AI 2.x에서 `jpyrust.embedding-model`을 설정하면 starter가 Spring AI `EmbeddingModel`인 `JPyRustEmbeddingModel`을 등록해, `VectorStore`가 로컬 모델로 색인하고 검색합니다. 다른 `EmbeddingModel`이 있으면 등록하지 않습니다.
    * **기능:** `TaskFailedException`이 Python 예외가 난 위치를 알려 줍니다. 메시지 끝에 바깥쪽부터 최대 5개 프레임이 붙습니다. 예: `ERROR ValueError: bad input (score_tasks.py:14 in score > features.py:30 in parse)`. 앞부분 `ERROR 예외타입: 메시지`는 그대로이므로, 메시지 전체를 비교하던 코드는 앞부분만 비교하도록 바꾸세요.
    * **의존성:** 기본 의존성과 내장 extras의 `numpy`를 2.3.5에서 2.4.6으로 올렸습니다. 기본값인 Python 3.11을 지원하는 마지막 `numpy`입니다. `numpy` 2.5, scipy 1.18, scikit-learn 1.10은 3.12 이상이 필요해 기본 버전을 올릴 때까지 쓰지 않습니다. `llm`·`embedding` extra의 huggingface_hub는 2.8.0, `vision` extra의 ultralytics는 8.4.250, `mlx` 백엔드의 mlx는 0.33.0으로 올렸습니다.
    * **문서:** Docker 이미지를 빌드할 때 `java -jar jpyrust.jar setup`을 실행해 컨테이너가 Python과 패키지를 내려받지 않고 시작하는 방법, debugpy로 워커에 Python 디버거를 붙이는 방법을 가이드에 추가했습니다. CLI 도움말에 `llm`, `embedding` extras와 `3.14t`를 추가했습니다.

* **v3.4.0**
    * **보안:** `llm` extra의 transformers를 4.57.1에서 5.27.1로 올렸습니다. 4.57.1에는 OSV 취약점이 13건(코드 실행 계열 여러 건, 대부분 5.x에서만 수정) 있었습니다. 요구 범위에 맞춰 tokenizers 0.23.3, huggingface_hub 2.7.0도 올렸고, `mlx` 백엔드는 transformers 5를 지원하는 mlx-lm 0.32.2로 올렸습니다.
    * **보안:** 작업 이름과 metadata를 워커의 한 줄 프로토콜에 넣기 전에 검사합니다. 작업 이름에 공백이나 줄바꿈이 있거나 metadata에 줄바꿈이 있으면, 워커가 다른 request ID(`input_../../x.dat`)를 읽거나 명령을 하나 더 실행하고 그 응답이 다음 호출로 갔습니다. 이런 이름은 원래 동작하지 않았으므로 정상 호출은 영향이 없고, 이제 Java에서 `IllegalArgumentException`을 던지며 네이티브 브리지에서도 한 번 더 막습니다.
    * **보안:** venv에 `setuptools<70`(69.5.1, CVE-2024-6345 외 3건) 대신 의존성 설치 때 `setuptools>=84.2.1`을 설치합니다. 의존성은 pip 기본 격리 빌드로 설치하며 openai-whisper 20250625도 그렇게 빌드됩니다. 기존 venv는 다음 `initialize()` 때 한 번 갱신됩니다.
    * **보안:** CUDA·ROCm용 torch는 PyPI를 함께 보지 않고 PyTorch 인덱스에서만 설치해, torch의 하위 의존성이 다른 인덱스의 더 높은 버전에서 오지 않게 했습니다. PyTorch 인덱스에 모두 있습니다.
    * **보안:** 256MB를 넘는 입력이나 공유 메모리를 쓸 수 없을 때 쓰는 입출력 데이터 파일을 소유자만 읽을 수 있게(0600) 만듭니다.

* **v3.3.1**
    * **수정:** `llm` extra가 모델을 `torch_dtype=` 대신 `dtype=`으로 불러옵니다. transformers 4.57은 `torch_dtype`을 쓰면 모델을 불러올 때마다 deprecated 경고를 냈습니다.
    * **테스트:** `TokenStreamer`를 실제 transformers의 `TextIteratorStreamer` 위에서 테스트해, 내부 동작이 바뀌는 transformers 업그레이드는 CI에서 실패합니다. 부하 테스트는 `workers(2).threads(2)`로도 돌고, 워커의 Arrow 출력을 Arrow Java로 읽는 테스트를 추가했습니다.
    * **문서:** PyTorch 추론에서는 일반 3.11 프로세스 하나의 `threads(4)`가 `workers(4)`와 같은 처리량(Apple M5에서 초당 634 대 528건)을 4분의 1 메모리(318 대 1,269MB)로 냈습니다. PyTorch가 GIL을 풀기 때문이며, GIL 없는 3.14t는 작업 시간이 Python 코드에 쓰일 때만 필요합니다. README에 JPyRust, 같은 프로세스 방식, Python 서비스 중 무엇을 고를지 적었고, API.md에 Arrow Java에 필요한 의존성과 JVM 옵션을 적었습니다.

* **v3.3.0**
    * **기능:** `pythonVersion("3.14t")`로 GIL이 없는 free-threaded CPython 3.14를 내려받습니다. `threads(n)`과 함께 쓰면 순수 Python 코드도 워커 프로세스 하나 안에서 병렬로 돕니다. Apple M5에서 3.14t 프로세스 하나에 `threads(4)`로 CPU 작업을 초당 820건 처리했고, `workers(4)`로 프로세스 4개를 쓴 경우는 922건이었습니다.
    * **기능:** 작업이 pandas·Polars DataFrame이나 pyarrow `Table`을 반환하면 Arrow IPC 스트림으로 보냅니다. Java에서는 Arrow Java로 읽습니다. 지금까지는 DataFrame을 반환하면 직렬화에 실패했습니다. 10만 행 기준 pyarrow가 약 1ms, 3.3MB로 쓰고, `DataFrame.to_json`은 26ms, 4.4MB입니다.
    * **기능:** `threads(n)`(`jpyrust.threads`, `-Djpyrust.threads`)으로 워커 프로세스 하나가 호출 n개를 Python 스레드에서 동시에 처리합니다. 스레드들은 모듈과 올려 둔 모델을 함께 써서, 동시 호출마다 프로세스를 띄울 필요가 없습니다. GIL을 푸는 C 확장 작업은 병렬로 돕니다(numpy: Apple M5에서 스레드 4개로 2.4배). 크래시나 타임아웃이 나면 그 프로세스의 모든 스레드가 함께 재시작됩니다.
    * **수정:** 3.2.0의 `llmBackend("mlx")`가 동작하지 않았습니다. 워커가 설정을 `llm` extra에 넘기지 않아 transformers로 돌았습니다. 이제 mlx-lm으로 돌고, 테스트가 실제로 로드된 모델의 백엔드를 확인합니다.

* **v3.2.0**
    * **기능:** Spring AI 연동. 클래스패스에 Spring AI 2.x가 있고(Spring Boot 4) `jpyrust.llm-model`을 설정하면, starter가 `llm` extra를 쓰는 `ChatModel`인 `JPyRustChatModel`을 등록합니다. `ChatClient`로 워커의 Hugging Face 모델에 묻고 답을 스트리밍할 수 있으며, 스트림을 취소하면 생성도 멈춥니다. 다른 `ChatModel`이 있으면 등록하지 않습니다.
    * **기능:** `llmBackend("mlx")`(`jpyrust.llm-backend`, `-Djpyrust.llm-backend`)로 `llm` extra를 PyTorch MPS 대신 Apple의 mlx-lm으로 돌립니다(Apple Silicon 전용). Apple M5에서 SmolLM2-360M은 2배(초당 153 대 75토큰), Qwen2.5-1.5B는 1.3배(40 대 31토큰) 빠르게 생성하지만 큰 모델은 첫 토큰이 늦어, 기본값은 `transformers`로 둡니다. mlx-lm은 이 백엔드를 고를 때만 설치됩니다.

* **v3.1.0**
    * **성능:** 호출마다 Java 쪽에서 입력과 출력을 두 번이 아니라 한 번씩만 복사합니다. 네이티브 브리지가 `byte[]`를 임시 direct 버퍼 없이 공유 메모리로 바로 읽고, 결과 배열도 공유 메모리에서 바로 만듭니다. Apple M5에서 1MB 왕복이 151µs에서 80µs로, 64KB가 27µs에서 16µs로 줄었습니다(p50). 16B 호출은 그대로입니다.
    * **수정:** 가상 스레드(Java 21+)에서 부른 호출이 Python이 도는 동안 캐리어 스레드를 붙잡지 않습니다. `call`, `callAsync`, `callStream`과 그 위에 만든 기능은 워커를 플랫폼 스레드에서 기다리고, 스트림은 `synchronized`(Java 21~23에서 고정을 일으킴) 대신 락을 씁니다. 지금까지는 `spring.threads.virtual.enabled=true`처럼 가상 스레드를 쓰면 느린 작업 몇 개가 다른 가상 스레드를 모두 멈출 수 있었습니다.
    * **테스트:** 실패, 워커 크래시, 중간에 닫는 스트림을 섞어 50만 번 호출한 뒤 부하 중에 브리지를 닫는 장시간 테스트를 추가했습니다. 파일 디스크립터, 힙, 워커 메모리, Python 프로세스, 공유 메모리, 임시 파일이 늘면 실패하며, 매주와 브리지를 바꾸는 PR에서 돕니다.
    * **문서:** [BENCHMARKS.md](BENCHMARKS.md)에 원시 소켓 서버, gRPC, Jep(JVM 안의 CPython)과의 비교를 넣었습니다. 프로세스 밖 방식 중에서는 모든 크기에서 JPyRust가 가장 빠르고, 같은 프로세스인 Jep은 2~5배 빠른 대신 크래시 격리가 없습니다.

* **v3.0.1**
    * **성능:** 네이티브 라이브러리를 링크 시점 최적화(LTO), 단일 코드 생성 단위, 심볼 제거로 빌드합니다. 플랫폼별로 33~43% 작아졌고(Windows는 9%), JAR은 2.7MB에서 2.2MB가 됐습니다. 벤치마크 결과는 그대로입니다.

* **v3.0.0**
    * **2.x에서 올릴 때** — 먼저 읽어 주세요(자세한 내용은 [3.0.0으로 옮기기](COMPATIBILITY.md#migrating-to-300)):
        * **Python 3.11~3.12도 3.13+ 고정 버전을 씁니다.** 기본 의존성과 내장 extras가 모든 Python 버전에서 `numpy` 2.3.5, torch 2.14.1, `pandas` 3.1.2와 최신 패키지로 고정됩니다. 3.11~3.12에서 쓰던 `numpy` 1.26.4, torch 2.2는 더 이상 쓰지 않습니다. 3.11~3.12에서 도는 작업 코드를 `numpy` 2, torch 2.14, `pandas` 3에서 확인하세요. 업그레이드 뒤 첫 `initialize()`에서 인스턴스가 다시 설치됩니다.
        * **내부 클래스를 공개 API에서 뺐습니다.** `NativeLoader`와 `JPyRustCli`는 `com.jpyrust.internal`로 옮겼고, `TaskProxy`는 public이 아닙니다(대신 `TaskCalls.proxy(type, calls)` 사용). 빈 클래스 `JPyRust`는 지웠습니다. `java -jar jpyrust.jar doctor` / `setup` / `version`은 그대로 동작합니다.
        * **JAR이 이름 있는 모듈이 됐습니다.** `module com.jpyrust`는 `com.jpyrust`만 export하고 `java.net.http`를 requires합니다. OpenTelemetry와 GraalVM SDK는 선택입니다. 클래스패스에서는 달라지는 것이 없습니다.

* **v2.5.0**
    * **기능:** `TaskCalls`로 직접 정한 호출 경로 위에 `proxy(...)` 방식의 인터페이스를 만들 수 있습니다. `call`, `callAsync`, `callStream`을 구현해 `TaskCalls.proxy(type, calls)`에 넘기면 됩니다. `JPyRustBridge`와 Spring starter의 `JPyRustTemplate`이 이를 구현하고, `JPyRustTemplate.proxy(...)`도 이제 이것을 씁니다. `TaskProxy.create(type, calls)`를 대신합니다.
    * **지원 중단 예정:** 내부용인 `NativeLoader`, `JPyRustCli`, `TaskProxy`(대신 `TaskCalls` 사용)와 빈 클래스 `JPyRust`를 제거 예정으로 표시했습니다. 3.0.0에서 `com.jpyrust.internal`로 옮깁니다(`JPyRust`는 삭제). 3.0.0에서는 Python 3.11~3.12도 3.13 이상과 같은 고정 버전(torch 2.14, `numpy` 2.3, `pandas` 3)을 씁니다. 자세한 내용은 [Planned for 3.0.0](COMPATIBILITY.md#migrating-to-300)을 보세요.
    * **수정:** GPU 메모리 부족을 네이티브 브리지의 메시지 매칭이 아니라 Python 예외 타입(`torch.OutOfMemoryError`, `torch.cuda.OutOfMemoryError`)으로 판별합니다. torch가 메시지 문구를 바꿔도 `GpuOutOfMemoryException`과 워커 재시작이 그대로 일어납니다. `MPS backend out of memory`라고 나오는 MPS의 `RuntimeError`도 지금처럼 메모리 부족으로 봅니다. 예외 메시지는 바뀌지 않습니다.
    * **기능:** GraalVM native image에서 `proxy(...)`에 넘기는 인터페이스에 `@Task` 메서드가 있으면 자동으로 등록되어, 애플리케이션이 리플렉션·프록시 항목을 따로 적지 않아도 됩니다. JAR에 든 빌드 시점 feature(`native-image.properties`의 `--features`)가 이전에 `reachability-metadata.json`에 적혀 있던 브리지의 JNI 접근도 등록합니다. `@Task`가 없는 인터페이스는 지금처럼 애플리케이션이 등록합니다. native image는 GraalVM for JDK 23 이상이 필요하며, CI는 예제를 GraalVM 23으로도 빌드합니다. GraalVM Gradle 플러그인으로 그 라인의 최신 릴리스가 아닌 GraalVM을 쓰면 플러그인의 메타데이터 저장소를 꺼야 합니다([API.md](API.md#graalvm-native-image) 참고).
    * **수정:** `close()`가 Python 워커를 바로 죽이지 않고 스스로 끝나게 합니다(stdin을 닫고, 3초 뒤에도 남아 있을 때만 종료시킴). Python이 쥐고 있던 자원을 정리하므로, 모델을 내려받을 때 `tqdm`처럼 `multiprocessing` 락을 쓴 워커를 닫은 뒤 나오던 `resource_tracker: There appear to be 1 leaked semaphore objects` 경고가 더 이상 나오지 않습니다. 시간 초과, 크래시, GPU 메모리 부족 뒤의 재시작은 지금처럼 워커를 바로 종료시킵니다.

* **v2.4.0**
    * **기능:** GraalVM native image를 지원합니다. JAR에 네이티브, Python 워커 파일, Rust 브리지가 JNI로 부르는 Java 멤버에 대한 native-image 메타데이터가 들어 있어, 별도 옵션 없이 GraalVM 25의 `native-image`로 빌드됩니다. `proxy(...)`에 넘기는 인터페이스는 애플리케이션이 등록합니다. CI는 `examples/quickstart`를 Linux와 macOS에서 GraalVM 25로 네이티브 실행 파일로 빌드해 실제 Python 워커로 실행합니다.

* **v2.3.0**
    * **기능:** x86_64·aarch64의 Alpine 등 musl 기반 Linux를 지원합니다. JAR에 `linux-x86_64-musl`, `linux-aarch64-musl` 네이티브가 들어가고 `/lib/ld-musl-*.so.1`이 있으면 이를 고르며, `initialize()`는 python-build-standalone의 musl용 CPython을 내려받습니다. 그래서 `alpine` 이미지에서도 추가 설정 없이 같은 코드가 돕니다. CI는 두 네이티브를 `rust:alpine`에서 빌드하고 `alpine:3.22`에서 실제 워커로 Java 테스트를 돌립니다.
    * **기능:** 내장 extras(`vision`, `audio`, `ml`, `llm`)가 Python 3.13과 3.14에서도 설치됩니다. torch 2.14.1과 각 패키지의 최신 버전을 쓰고, 3.11~3.12는 기존 torch 2.2 고정을 유지합니다. `torch("auto")`는 쓰는 Python 버전에 맞는 torch 고정 버전을 읽고 `cu129`, `cu130`, `cu132` 빌드도 알기 때문에, 3.13 이상에서 CUDA 12.6~12.9 드라이버는 `cu126`을 받습니다.
    * **기능:** OpenTelemetry 트레이싱. 클래스패스에 `opentelemetry-api`가 있으면(선택 사항이며 JPyRust가 의존하지 않음) `call`, `callAsync`, `callStream`이 client span을 만들고 W3C `traceparent`를 워커로 보냅니다. 워커에 `opentelemetry` 패키지가 있으면 작업을 그 아래 server span에서 실행하므로, Java와 Python의 span이 trace 하나로 이어집니다. Spring Boot처럼 전역으로 등록하지 않는 인스턴스는 `JPyRustTracing.use(openTelemetry)`로 지정합니다.
    * **기능:** `bridge.proxy(MyTasks.class)`(그리고 `JPyRustTemplate.proxy(...)`)가 Java 인터페이스를 작업으로 구현합니다. 메서드는 이름이 같은 작업이나 `@Task("NAME")`의 작업에 대응하고, `byte[]`·`String`·`NDArray` 입력과 선택적 `args`를 받으며, `void`·`byte[]`·`String`·`NDArray`·숫자·`boolean` 또는 그것들의 `CompletableFuture`·`Stream`을 돌려줍니다. 지원하지 않는 시그니처는 프록시를 만들 때 거부합니다.
    * **기능:** `extras("llm")`과 `llmModel(...)`로 Hugging Face 채팅 모델을 워커에서 CUDA, MPS 또는 CPU로 서빙합니다. 스트리밍 작업 `LLM`은 프롬프트나 채팅 메시지를 받아 답을 조각 단위로 돌려주고, 스트림을 닫으면 생성을 멈춥니다. Spring starter에 `jpyrust.llm-model`이 추가되고, `examples/llm-chat`은 이를 Server-Sent Events로 전달합니다.
    * **기능:** `jpyrust.to_device(array, dtype=None, device=None)`는 작업 입력 배열을 `config["device"]`의 `torch` 텐서로 옮깁니다. `torch.from_numpy`의 읽기 전용 경고도, 호스트에서 한 번 더 하는 복사도 없고, `cpu`에서는 쓸 수 있는 사본을 돌려줍니다.
    * **수정:** `close()` 없이 버려진 스트림·브리지·Batcher를 가비지 컬렉션 때 정리하고(`java.lang.ref.Cleaner`) 경고를 남깁니다. 닫지 않은 스트림은 취소되어 워커를 돌려주고, 닫지 않은 브리지는 Python 워커와 비동기 스레드를 멈추며, 닫지 않은 Batcher는 타이머 스레드를 멈춥니다. 전에는 JVM이 끝날 때까지 워커나 프로세스가 잡혀 있었습니다. 네이티브 세션이 브리지를 강한 JNI 참조로 붙잡아 모든 브리지가 수거되지 않던 문제도 함께 고쳤습니다.
    * **기능:** `bridge.batcher(task)`로 만드는 `Batcher`가 `submit(NDArray)` 호출들을 첫 축으로 쌓아(최대 `maxBatch`개 또는 `maxWait`까지) 배열 하나로 작업을 한 번 실행하고, 결과를 나눠 각 호출의 `CompletableFuture`에 돌려줍니다. Apple M5 GPU에서 MLP가 요청마다 호출할 때보다 초당 15~18배 많은 요청을 처리했습니다.

* **v2.2.0**
    * **기능:** `devices("cuda:0", "cuda:1")`로 GPU마다 워커 하나를 띄웁니다. 워커마다 `CUDA_VISIBLE_DEVICES`가 달라서 작업 코드는 항상 `cuda:0`만 씁니다. `"cpu"`는 그 워커에서 GPU를 모두 숨기고, `"mps"`는 Apple Silicon GPU를 씁니다.
    * **기능:** `torch("auto" | "cpu" | "cu121" | ...)`로 pip이 설치할 torch 빌드를 고릅니다. `auto`는 NVIDIA 드라이버의 CUDA 버전을 읽어 고정된 torch 버전용으로 배포된 가장 새 빌드를 고르고, GPU가 없으면 `cpu`를 골라 수 GB의 CUDA 라이브러리를 피합니다.
    * **기능:** 코드 수정 없이 실행할 때 설정을 고를 수 있습니다. `-Djpyrust.python-version`, `-Djpyrust.torch`, `-Djpyrust.devices`, `-Djpyrust.workers` 또는 같은 이름의 `JPYRUST_*` 환경변수입니다. Spring starter에는 `jpyrust.torch`, `jpyrust.devices`가 추가됩니다.
    * **기능:** JAR을 바로 실행할 수 있습니다. `java -jar jpyrust-<version>.jar doctor`는 머신의 GPU와 추천 설정을 보여 주고, `setup`은 인스턴스를 미리 설치합니다(예: Docker 빌드).
    * **기능:** CUDA·MPS 메모리 부족은 `GpuOutOfMemoryException`(`TaskFailedException` 하위)으로 오고, GPU 메모리를 비우도록 워커를 재시작합니다. `STATUS`와 헬스 체크에 GPU 이름과 메모리 사용량이 나옵니다(Apple Silicon에서는 칩 이름과 MPS가 잡은 메모리). `doctor`가 Apple 칩 이름을 보여 줍니다.

* **v2.1.0**
    * **동작 변경:** Windows도 python.org의 임베디드 3.11.9와 pip wheel 대신 python-build-standalone의 CPython 3.11.18을 내려받아 macOS·Linux와 같은 방식으로 venv를 만듭니다. 기존 Windows 인스턴스 디렉터리는 다음 `initialize()` 때 한 번 다시 설치됩니다.
    * **기능:** 스트리밍. `yield`하는 작업을 `callStream(task, input, args)`로 `java.util.stream.Stream`처럼 읽습니다. 값은 만들어지는 대로 도착하고, 워커는 Java가 다음 값을 요청할 때까지 기다리며, 스트림을 닫으면 제너레이터가 멈춥니다(`finally` 블록 실행). 작업 타임아웃은 값 하나마다 적용됩니다. `JPyRustTemplate.callStream`은 스트림당 타이머 하나를 기록하고, `examples/spring-boot`는 제너레이터를 Server-Sent Events로 보냅니다. 제너레이터 작업을 `call`로 부르면 이제 명확한 `TaskFailedException`이 납니다.
    * **기능:** `NDArray`로 타입과 shape가 있는 배열을 Python과 주고받습니다. `bridge.call(task, NDArray.of(floats, 32, 128), args)`는 작업에 `numpy.ndarray`를 넘기고, 작업이 만든 배열을 돌려받습니다. 전송 형식이 NumPy `.npy`라 JSON이나 원소별 인코딩이 없으며, float32, float64, int8/16/32/64, uint8, bool을 지원합니다. `numpy.ndarray`를 반환하는 작업은 이제 JSON 직렬화 오류 대신 `.npy` 바이트를 돌려줍니다.
    * **기능:** `pythonVersion("3.12")`로 내려받을 CPython을 고릅니다. 3.11(기본), 3.12, 3.13, 3.14 중 하나이며 Spring starter에서는 `jpyrust.python-version`입니다. 바꾸면 인스턴스의 venv를 다시 만듭니다. 기본 의존성은 3.11~3.12에서 `numpy` 1.26.4, 3.13 이상에서 2.3.5로 고정하고, 내장 extras는 3.11~3.12에서만 설치되며 그보다 새 버전에서는 바로 실패합니다.

* **v2.0.1**
    * **수정:** `jpyrust-spring-boot-starter`가 Spring Boot 4에서도 `jpyRust` 헬스 체크와 `jpyrust.calls` 타이머를 등록합니다. Boot 4에서 health·metrics 클래스의 패키지가 바뀌어, 4.x에서는 호출은 되지만 둘 다 조용히 빠져 있었습니다. 이제 starter를 Boot 3.2.1과 4.2.0에서 모두 테스트합니다.
    * **기타:** `windows-sys` 0.61, GitHub Actions 버전 업데이트, 쓰지 않는 `lazy_static` 의존성 제거. 예제와 `demo-web`은 Spring Boot 4.2를 씁니다.

* **v2.0.0**
    * **1.x에서 올릴 때** — 먼저 읽어 주세요:
        * **내장 작업은 선택형 extras입니다.** `vision`(YOLO, 엣지 검출), `audio`(Whisper), `ml`(TextBlob 감정 분석, 회귀). 기본 설치는 `numpy`뿐이라 `extras("vision")` / `extras("audio")` / `extras("ml")`을 부르지 않으면 `ultralytics`(AGPL-3.0), `torch`, Whisper를 설치하지 않습니다. extra 없이 내장 작업을 부르면 `Task YOLO requires extras("vision")` 오류가 납니다.
        * **실패하면 `null`이나 오류 문자열 대신 예외를 던집니다.** 모든 실패는 `JPyRustException`(`RuntimeException`)입니다. `TaskFailedException`(Python 작업이 예외를 냄), `WorkerTimeoutException`(타임아웃 초과, 워커 재시작), `WorkerCrashedException`(세그폴트 등으로 워커가 죽음). `processImage`, `processAudio`, `processEdgeDetection`, `processNlp`, `processRegression`, `sendTask` 모두 해당합니다. `initialize()` 전이나 `close()` 후 호출은 `IllegalStateException`, Python 워커가 뜨지 않으면 `initialize()`가 예외를 던집니다. [README](README_KR.md)의 *오류 처리와 타임아웃*을 참고하세요.
        * **Python은 첫 실행 때 내려받습니다.** macOS·Linux는 더 이상 `uv`나 시스템 Python이 필요 없습니다. 첫 `initialize()`가 포터블 CPython 3.11.18(python-build-standalone)을 내려받아 SHA-256을 검증합니다. Windows는 JAR에 ~400MB Python을 넣지 않고, python.org의 임베디드 Python 3.11.9와 고정된 `pip` wheel을 내려받습니다(둘 다 SHA-256 검증). 내려받은 파일은 `~/.jpyrust/cache`에 캐시돼 인스턴스끼리 함께 씁니다. 네트워크가 없으면 `python(Path)`를 쓰세요.
        * **`plugins/` 디렉터리 로더를 없앴습니다.** JAR에서 풀린 적이 없었습니다. `@task`와 `moduleDir(...)`로 작업을 등록하세요.
        * **YOLO `bbox`가 원본 이미지 픽셀 좌표입니다.** 폭 640px 초과 이미지는 지금까지 줄인 이미지 기준 좌표로 나왔습니다.
        * **로그는 `System.Logger`(`com.jpyrust`)로 남깁니다.** `System.out`/`System.err`를 쓰지 않습니다. 네이티브 로딩과 pip 출력은 `DEBUG`라 기본 설정에선 안 보입니다.
        * **기존 설치는 `pip install`을 한 번 더 실행합니다.** `.installed` 마커에 의존성 목록의 SHA-256을 기록하고, 다르면 다시 설치합니다.
        * **Maven Central 좌표.** `io.github.farmer0010:jpyrust`, `io.github.farmer0010:jpyrust-spring-boot-starter`로 배포합니다. JitPack은 `com.github.farmer0010:JPyRust`를 유지합니다.
    * **기능:** 내 Python 코드 호출. `jpyrust` 모듈의 `@task`로 함수를 등록하고, `moduleDir(Path)`로 모듈 위치를, `requirements(Path)`로 의존성 목록을 지정한 뒤 `call(task, bytes, args)` / `call(task, text)`로 호출합니다. 결과는 바이트, UTF-8 문자열, JSON으로 옵니다.
    * **기능:** `workers(n)`으로 브리지 하나 뒤에 Python 프로세스 `n`개를 띄웁니다. 여러 스레드의 호출이 병렬로 돌아 CPU를 쓰는 Python이 GIL 하나에 묶이지 않습니다. `callAsync(task, bytes, args)`는 `CompletableFuture`를 돌려줍니다.
    * **기능:** `timeouts(startup, task)`, `model(path, confidence)`, `whisperModel(path)`로 `initialize()` 전에 설정합니다. 긴 `initialize(...)` 오버로드도 그대로 동작합니다.
    * **기능:** `python(Path)`로 이미 있는 인터프리터에서 venv를 만듭니다(`python -m venv --system-site-packages`). 모든 OS에서 동작하며 오프라인·사내망·컨테이너 환경용입니다.
    * **기능:** `JPyRustBridge`가 `AutoCloseable`을 구현합니다.
    * **기능:** `jpyrust-spring-boot-starter`가 `jpyrust.*` 설정으로 브리지를 구성하고, `JPyRustTemplate`을 제공하며, Micrometer 타이머 `jpyrust.calls`(태그 `task`, `outcome`)와 Actuator 헬스 체크를 추가합니다.
    * **기능:** `sendTask(taskType, metadata)`로 등록된 임의 작업을 호출하고 결과를 UTF-8 문자열로 받습니다.
    * **기능:** OpenAI Whisper 오디오 전사(`processAudio(data, length, sampleRate)`, `audio` extra). 이제 Windows에서도 됩니다.
    * **기능:** Apple Silicon에서 CUDA·CPU와 함께 MPS(Metal) 디바이스를 지원합니다.
    * **성능:** 모든 호출이 파일이나 호출마다 만드는 세그먼트 대신, 재사용하며 필요할 때 늘어나는(최대 256MB) 공유 메모리 버퍼로 데이터를 주고받습니다. Apple M5에서 16B 왕복이 0.22ms에서 0.016ms로, 1MB가 0.67ms에서 0.19ms로 줄었습니다(p50). 더 큰 출력은 파일로 넘어가므로 출력 크기 제한이 없습니다. Linux에서는 버퍼를 `/dev/shm` 여유 공간의 절반 안으로 유지해, Docker 기본값 64MB에서도 크래시 위험이 없습니다.
    * **수정:** Rust JNI 진입점을 `catch_unwind`로 감싸 네이티브 panic이나 JNI 오류가 JVM을 종료시키지 않고 Java 예외로 옵니다. 호출 도중 `close()`가 네이티브 상태를 해제하는 문제를 막았습니다.
    * **수정:** Python 워커 대기에 실제로 동작하는 타임아웃을 적용했습니다(기동 600초, 작업 300초, 변경 가능). 멈추거나 죽은 워커는 종료되고 다음 호출 때 다시 뜹니다. 기존 기동 타임아웃은 한 번도 동작하지 않았습니다.
    * **수정:** `initialize(...)`에 넘긴 `modelPath`/`confidence`/Whisper 모델이 Python에 전달됩니다. 지금까지는 무시됐습니다.
    * **수정:** `numpy`/`opencv`가 없어도 Python 워커가 뜨고, 이를 쓰는 작업만 실패합니다. Windows 의존성 설치 실패는 무시되지 않고 `initialize()`가 예외를 던집니다.
    * **수정 (demo-web):** 이미지·웹캠 페이지가 YOLO 검출 결과를 캔버스에 그립니다. `/api/plugin/MATH_ADD`는 `demo-web/python/tasks/`의 `@task` 모듈을 실행합니다.
    * **보안:** Windows 공유 메모리 매핑 권한을 Everyone에서 소유 사용자와 SYSTEM(`D:P(A;;GA;;;OW)(A;;GA;;;SY)`)으로 제한했습니다.
    * **빌드:** `rust-bridge` 버전을 라이브러리와 맞추고, `Cargo.toml`과 `gradle.properties`가 다르면 CI가 실패합니다. JAR에 정적으로 링크된 Rust 크레이트 고지문 `META-INF/THIRD_PARTY_NOTICES.md`를 넣었습니다. Maven Central 아티팩트는 sources·javadoc JAR과 서명된 POM을 포함합니다.
    * **문서:** 상주 Python HTTP 서버와 비교한 JMH 벤치마크([BENCHMARKS.md](BENCHMARKS.md)), [API 문서](API.md), [지원 매트릭스와 버전 정책](COMPATIBILITY.md), 실행 가능한 `examples/quickstart`·`examples/spring-boot`를 추가했습니다.

* **v1.3.1**
    * **Linux/Docker 지원:** `setupEmbeddedPython`이 OS를 감지해서 Linux에서는 Windows 전용 임베디드 배포판 대신 시스템 `python3`를 사용.
    * **커스텀 파라미터:** 커스텀 AI 모델 설정을 위한 `initialize(workDir, modelPath, confidence)` 오버로드 추가.
    * **하위 호환:** 기존 `initialize(workDir)`도 기본값(`yolov8n.pt`, `0.5f`)으로 그대로 동작.

* **v1.3.0**
    * **대규모 리팩토링:** 멀티 인스턴스(Multi-Instance) 아키텍처로 전환.
    * **Breaking Change:** Static 메서드 제거 및 생성자(`new`) 기반 초기화 도입.
    * **기능 추가:** 인스턴스별 작업 디렉토리 격리 (`~/.jpyrust/cam1`).

* **v1.2.0**
    * **성능:** Win32 API 직접 호출을 통해 Windows 환경에서 공유 메모리(SHMEM) 기능 복구.
    * **보안:** 커스텀 보안 기술자(Security Descriptor)를 적용하여 `WinError 5` 근본 해결.

* **v1.1.0**
    * 초기 Windows 지원 및 파일 기반 IPC 폴백 모드 추가.
