# JPyRust 사용자 가이드

Java 애플리케이션에서 JPyRust를 설치하고, 초기화하고, 호출하는 실전 가이드입니다. 아키텍처와 벤치마크 수치는 [메인 README](../README.md)를 참고하세요. [English Guide](GUIDE.md).

## 목차

- [요구 사항](#요구-사항)
- [설치](#설치)
- [기본 사용법](#기본-사용법)
- [초기화 옵션](#초기화-옵션)
- [태스크 종류](#태스크-종류)
  - [YOLO 객체 탐지](#yolo-객체-탐지)
  - [엣지 검출](#엣지-검출)
  - [NLP 감성 분석](#nlp-감성-분석)
  - [선형 회귀](#선형-회귀)
- [멀티 인스턴스 사용법](#멀티-인스턴스-사용법)
- [플랫폼별 참고사항](#플랫폼별-참고사항)
- [Docker 이미지에 Python 미리 준비하기](#docker-이미지에-python-미리-준비하기)
- [컨테이너와 Kubernetes에서 실행하기](#컨테이너와-kubernetes에서-실행하기)
- [GPU 서버에서 워커 돌리기](#gpu-서버에서-워커-돌리기)
- [벤치마크 직접 돌려보기](#벤치마크-직접-돌려보기)
- [Python 작업 디버깅](#python-작업-디버깅)
- [문제 해결](#문제-해결)

## 요구 사항

| 항목 | 요구 사항 |
| :--- | :--- |
| Java | 17 이상 |
| 플랫폼 | Windows x86_64, macOS(Apple Silicon, Intel), Linux x86_64·aarch64(glibc 또는 musl/Alpine). [호환성](COMPATIBILITY.md) 참고 |
| Python | 필요 없음. Windows·macOS·Linux 모두 첫 실행 때 체크섬 검증된 포터블 CPython(python-build-standalone, 기본 3.12, `pythonVersion(...)`으로 3.11, 3.13, 3.14)을 내려받아 격리된 venv를 만듭니다. Alpine(musl)도 지원합니다. |
| Docker | glibc와 Alpine 이미지에서 동작합니다. [이미지에 미리 준비](#docker-이미지에-python-미리-준비하기)하지 않으면 첫 실행 때 컨테이너 안으로 Python을 내려받습니다. |

## 설치

Maven Central에서 의존성을 추가하세요.

Gradle (`build.gradle.kts`):

```kotlin
dependencies {
    implementation("io.github.farmer0010:jpyrust:4.3.0")
    // Spring Boot: implementation("io.github.farmer0010:jpyrust-spring-boot-starter:4.3.0")
}
```

Maven (`pom.xml`):

```xml
<dependency>
    <groupId>io.github.farmer0010</groupId>
    <artifactId>jpyrust</artifactId>
    <version>4.3.0</version>
</dependency>
<!-- Spring Boot: artifactId jpyrust-spring-boot-starter -->
```

JitPack(`com.github.farmer0010.JPyRust:JPyRust:<tag>`)도 모든 태그를 계속 제공하지만, 그 JAR에는 Linux x86_64, macOS Apple Silicon, Windows x86_64용 네이티브만 들어 있습니다. Linux aarch64, Alpine, Intel Mac에서는 Maven Central을 쓰세요.

## 기본 사용법

Python 함수를 작업으로 등록하고 Java에서 호출합니다:

```python
# python/tasks/text_tasks.py
from jpyrust import task

@task("WORD_COUNT")
def word_count(data: bytes, args: str):
    return {"words": len(data.decode("utf-8").split())}
```

```java
import com.jpyrust.JPyRustBridge;
import java.nio.file.Path;

public class TextService {
    public String countWords(String text) {
        try (JPyRustBridge bridge = new JPyRustBridge("text").moduleDir(Path.of("python/tasks"))) {
            bridge.initialize(); // 첫 실행 때 ~/.jpyrust/text 에 Python을 준비
            return bridge.call("WORD_COUNT", text); // {"words": 2}
        }
    }
}
```

실제 애플리케이션에서는 브리지를 한 번 만들어 재사용하세요. `initialize()`가 띄운 Python 워커는 `close()`할 때까지 떠 있습니다.

처음 써보시는 분들이 헷갈리기 쉬운 부분들:

- **`initialize()`는 처음 한 번만 느립니다.** 인스턴스 디렉터리별로 첫 호출에서 포터블 CPython을 내려받고 venv를 만들어 의존성을 설치합니다. 네트워크와 패키지에 따라 수 초에서 수 분까지 걸리고, 각 단계는 `com.jpyrust` 로거가 INFO로 남깁니다. `pip install`이 실패하면 예외 끝에 pip 출력의 마지막 줄들이 붙습니다. 이후 실행은 `~/.jpyrust/<instanceId>/`의 `.installed` 마커를 보고 재사용해서 빠릅니다.
- **다 쓰면 항상 `close()`를 호출**하세요(또는 try-with-resources). 안 그러면 상시 대기 중인 Python 워커 프로세스가 백그라운드에 계속 남아있습니다.
- 배열, 스트리밍, 타입 지정 호출과 모든 옵션은 [README 빠른 시작](README_KR.md)과 [API 문서](API.md)를 보세요.
## 초기화 옵션

```java
// 1. 기본값: model=yolov8n.pt, confidence=0.5, 작업 디렉터리=~/.jpyrust/<instanceId>
bridge.initialize();

// 2. 커스텀 작업 디렉터리, 모델/신뢰도는 기본값
bridge.initialize("/var/lib/myapp/cam1");

// 3. 커스텀 모델 + 신뢰도 임계값 (v1.3.1+)
bridge.initialize("/var/lib/myapp/cam1", "custom_model.pt", 0.25f);

// 4. 공유 메모리 세션 키까지 전부 직접 지정
bridge.initialize("/var/lib/myapp/cam1", "custom_model.pt", 0.25f, "my-session-key");
```

`modelPath`는 Python 쪽 Ultralytics `YOLO(...)` 생성자가 그대로 받는 값입니다 — `.pt` 파일 절대경로거나, Ultralytics가 알아서 받아올 수 있는 모델 이름이면 됩니다. 모델 로드에 실패해도 JPyRust가 죽지는 않습니다 — YOLO 탐지 호출이 그냥 빈 탐지 결과(`{"detections": []}`)를 반환할 뿐입니다.

`initialize()`는 인스턴스당 멱등적입니다: 같은 `JPyRustBridge` 객체에 두 번 호출해도 두 번째 호출은 아무 일도 하지 않습니다.

## 태스크 종류

이 내장 태스크들은 JPyRust 초기 버전부터 있던 것이고 `vision`이나 `ml` extras가 필요합니다. 새 코드는 [기본 사용법](#기본-사용법)처럼 직접 작업을 등록하세요. 각 태스크 종류는 `JPyRustBridge`에 각자의 public 메서드가 있습니다. 내부적으로는 전부 같은 네이티브 `executeTask` 호출을 거치고, 상시 대기 데몬이 태스크 이름으로 분기합니다.

### YOLO 객체 탐지

```java
byte[] result = bridge.processImage(directBuffer, length, width, height, channels);
// -> {"detections": [{"bbox": [x, y, w, h], "label": "person", "score": 0.87}, ...]}
```

`processImage`는 인코딩된 이미지(JPEG/PNG 바이트, 즉 `.jpg` 파일을 그대로 읽은 바이트)를 기대합니다. 원본 픽셀 배열이 아닙니다. OpenCV `imdecode`로 디코딩하므로 `width`/`height`/`channels`는 쓰이지 않고 `0`을 넘겨도 됩니다. `ByteBuffer`는 반드시 direct 버퍼(`ByteBuffer.allocateDirect(...)`)여야 합니다. 네이티브 쪽이 메모리 주소로 직접 읽기 때문입니다.

직접 요청 ID를 지정할 수 있는 오버로드도 있습니다(로그/트레이스 연결에 유용):

```java
byte[] result = bridge.processImage(directBuffer, length, width, height, channels, myRequestId);
```

### 엣지 검출

`processImage`와 달리 이 메서드는 **원본 픽셀 바이트**(인코딩된 JPEG/PNG 아님)를 기대합니다 — `width`/`height`/`channels`로 버퍼를 어떻게 해석할지 알려주면, OpenCV Canny 필터를 돌려서 인코딩된 JPEG를 반환합니다.

```java
byte[] jpegResult = bridge.processEdgeDetection(rawPixelBytes, width, height, channels);
```

### NLP 감성 분석

Python 쪽에서 `pandas`/`scikit-learn`/`TextBlob`으로 처리합니다.

```java
String result = bridge.processNlp("This library saved me a ton of latency!");
// -> "POSITIVE (Polarity: 0.62)"
```

### 선형 회귀

```java
String points = "[[1,2],[2,4],[3,6]]"; // [x, y] 쌍의 배열
String result = bridge.processRegression(points);
// -> "Slope: 2.0000, Intercept: 0.0000"
```

## 멀티 인스턴스 사용법

`JPyRustBridge` 인스턴스는 각각 완전히 독립적입니다 — 각자 자신만의 Python 데몬 프로세스, 작업 디렉터리, 공유 메모리 세션을 가집니다. 여러 카메라 스트림을 병렬로 처리하는 것이 원래 의도된 사용법입니다:

```java
JPyRustBridge cam1 = new JPyRustBridge("cam1");
JPyRustBridge cam2 = new JPyRustBridge("cam2");
cam1.initialize();
cam2.initialize();

// 서로 다른 스레드에서 동시에 호출해도 됩니다 —
// 각자 자신만의 데몬 프로세스와 공유 메모리 세그먼트를 소유합니다.
```

작업 디렉터리는 기본적으로 `~/.jpyrust/<instanceId>`라서, 기본값만 써도 `instanceId`가 다르면 서로 겹치지 않습니다.

## 플랫폼별 참고사항

- **Windows / macOS / Linux**: python-build-standalone의 포터블 CPython을 내려받아 SHA-256을 검증하고 `~/.jpyrust/cache`에 캐시한 뒤, 그걸로 전용 venv(`~/.jpyrust/<instanceId>/venv`)를 만듭니다. 미리 설치할 것은 없습니다. `pythonVersion("3.12")` 이상으로 더 새 인터프리터를 고를 수 있고, 바꾸면 venv를 다시 만듭니다.
- **Docker**: glibc 기반 이미지에서 동작하며, [이미지에 미리 준비](#docker-이미지에-python-미리-준비하기)하지 않으면 첫 `initialize()`가 컨테이너 안으로 Python을 내려받습니다. Docker 기본값(64MB)보다 큰 공유 메모리 버퍼가 필요하면 `--shm-size`를 늘리세요(더 큰 데이터는 파일로 넘어감).
- Maven Central JAR에는 일곱 플랫폼(macOS Apple Silicon·Intel, glibc·musl의 Linux x86_64·aarch64, Windows x86_64)용 네이티브 라이브러리가 들어 있어서 직접 빌드할 필요가 없습니다. 그 밖의 플랫폼에서는 감지한 `os.name`/`os.arch`와 지원 목록을 알려 주는 메시지와 함께 로드가 실패합니다.

## Docker 이미지에 Python 미리 준비하기

첫 `initialize()`는 CPython을 내려받고 pip로 의존성을 설치합니다. 몇 초에서 몇 분이 걸리고 네트워크가 필요합니다. 이미지를 빌드할 때 JPyRust JAR의 `setup`을 실행해 두면 컨테이너는 모든 것이 준비된 상태로 시작합니다.

```dockerfile
FROM eclipse-temurin:21-jre
RUN useradd --create-home app
ADD --chmod=644 https://repo1.maven.org/maven2/io/github/farmer0010/jpyrust/4.3.0/jpyrust-4.3.0.jar /opt/jpyrust.jar
USER app
RUN java -jar /opt/jpyrust.jar setup --instance app --extras ml
COPY --chown=app app.jar /app/app.jar
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

애플리케이션은 같은 설정으로 초기화합니다. `new JPyRustBridge("app").extras("ml").initialize()`, Spring Boot starter라면 `jpyrust.instance-id=app`, `jpyrust.extras=ml`입니다. 이렇게 만든 이미지는 `--network none` 컨테이너에서 0.5초 만에 준비됐고, 이미지는 Python 약 160MB, `ml` venv 약 420MB만큼 커졌습니다.

- **설정을 같게 맞추세요.** 인스턴스 디렉터리, Python 버전(또는 `--python`), torch 빌드, extras(순서까지), requirements 파일이 애플리케이션과 같을 때만 venv를 재사용합니다. 다르면 첫 `initialize()`에서 다시 설치하며, 네트워크가 없는 컨테이너에서는 실패합니다.
- **같은 사용자로 실행하세요.** Python과 venv는 빌드한 사용자의 `~/.jpyrust` 아래에 들어가므로, 애플리케이션을 실행할 사용자로 `setup`을 돌리세요.
- **JPyRust 버전을 애플리케이션 의존성과 같게 하세요.** 버전이 다르면 내장 requirements가 달라 다시 설치할 수 있습니다.
- **직접 만든 작업:** 애플리케이션의 `moduleDir(...)`, `requirements(...)`와 같게 `--module-dir`, `--requirements`를 넘기세요.
- **모델 파일은 포함되지 않습니다.** 내장 작업은 처음 쓸 때 가중치를 내려받습니다(YOLO·Whisper 가중치, `llm`의 Hugging Face 모델). 이미지에 복사하거나 볼륨으로 마운트하세요.

## 컨테이너와 Kubernetes에서 실행하기

위 절처럼 이미지에 Python을 준비한 다음, 다음 네 가지를 확인하세요.

**임의 UID와 읽기 전용 루트 파일 시스템.** JPyRust는 Python을 `~/.jpyrust`에 두고, `~`는 JVM의 `user.home`입니다. OpenShift처럼 `/etc/passwd`에 없는 UID로 실행하면 `user.home`이 `/`가 되어 `initialize()`가 `AccessDeniedException: /.jpyrust`로 실패합니다. 디렉터리를 고정하고, 그런 UID는 그룹 0으로 실행되므로 그룹에 쓰기 권한을 주세요:

```dockerfile
FROM eclipse-temurin:21-jre
ADD --chmod=644 https://repo1.maven.org/maven2/io/github/farmer0010/jpyrust/4.3.0/jpyrust-4.3.0.jar /opt/jpyrust.jar
ENV JAVA_TOOL_OPTIONS="-Duser.home=/opt/jpyrust-home"
RUN java -jar /opt/jpyrust.jar setup --instance app --extras ml \
    && chgrp -R 0 /opt/jpyrust-home && chmod -R g=u /opt/jpyrust-home
COPY app.jar /app/app.jar
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

이렇게 만든 이미지를 `--user 12345:0 --network none`으로 실행하면 브리지가 0.1초 안에 준비됐습니다. `initialize()`는 실행 중에도 씁니다. venv 옆 인스턴스 디렉터리의 워커 스크립트를 새로 풀어 놓고, `~/.jpyrust/shm`에 공유 메모리 세그먼트를 기록하고, 네이티브 라이브러리를 `java.io.tmpdir`에 풀어 놓습니다(실행 권한이 있어야 함). `readOnlyRootFilesystem: true`라면 `/opt/jpyrust-home`용 `emptyDir`를 init 컨테이너로 이미지 내용으로 채우고, `/tmp`용 `emptyDir`도 하나 주세요:

```yaml
initContainers:
  - name: jpyrust-home
    image: your-image
    command: ["sh", "-c", "cp -R /opt/jpyrust-home/. /seed/"]
    volumeMounts:
      - { name: jpyrust-home, mountPath: /seed }
containers:
  - name: app
    image: your-image
    securityContext: { readOnlyRootFilesystem: true }
    volumeMounts:
      - { name: jpyrust-home, mountPath: /opt/jpyrust-home }
      - { name: tmp, mountPath: /tmp }
volumes:
  - { name: jpyrust-home, emptyDir: {} }
  - { name: tmp, emptyDir: {} }
```

venv는 자기 절대 경로를 가리키므로 볼륨은 이미지에서와 같은 경로에 마운트해야 합니다. `cp -a` 말고 `cp -R`을 쓰세요. root가 아닌 사용자는 볼륨 루트의 시간 정보를 보존하지 못하고, 그 때문에 init 컨테이너가 오류로 끝납니다.

**공유 메모리.** 호출 데이터는 `/dev/shm`을 거치는데, Docker와 Kubernetes 파드의 기본값은 64MB입니다. 버퍼 하나는 남은 공간의 절반까지만 쓰므로, 더 큰 데이터는 파일로 넘어가 느려집니다. `docker run --shm-size=1g`로 늘리거나 Kubernetes에서는 이렇게 하세요:

```yaml
containers:
  - volumeMounts:
      - { name: dshm, mountPath: /dev/shm }
volumes:
  - name: dshm
    emptyDir: { medium: Memory, sizeLimit: 1Gi }
```

메모리 기반 `emptyDir`는 컨테이너 메모리 한도에 포함됩니다.

**Probe.** Spring Boot 스타터와 Actuator를 쓰면 `/actuator/health`에 `jpyRust` 컴포넌트가 생깁니다. 쉬는 워커에 `STATUS`를 보내고, 워커가 모두 바쁘면 기다리지 않고 `all workers busy`로 보고하며 UP을 유지하므로 부하가 걸린 파드가 재시작되지 않습니다. readiness 그룹에 넣고 liveness는 JVM에 맡기세요:

```properties
management.endpoint.health.probes.enabled=true
management.endpoint.health.group.readiness.include=readinessState,jpyRust
jpyrust.queue-timeout=2s
```

`queue-timeout`을 주면 워커가 모두 2초 동안 바쁠 때 호출이 `WorkerBusyException`을 던집니다. 이를 HTTP 503으로 응답하면 요청이 쌓이지 않고 클라이언트가 다시 시도합니다. 둘 다 4.3.0 다음 릴리스부터이며, 4.3.0의 헬스 체크는 쉬는 워커를 기다리고 `queue-timeout`이 없습니다. 이미지에 Python을 준비하지 않았다면 첫 `initialize()`가 애플리케이션이 시작되는 동안 설치하므로, 그만큼 여유를 둔 `startupProbe`를 주세요(torch는 수 분).

**용량 산정.** `workers(n)`의 워커 하나하나가 import한 패키지와 모델을 따로 가진 Python 프로세스이므로, 메모리는 대략 워커 하나의 상주 크기의 n배입니다. 한도를 정하기 전에 워커 하나를 재 보세요. Micrometer 게이지 `jpyrust.workers`(`state=idle|busy`)와 `jpyrust.calls.waiting`을 보면 n이 모자란지 알 수 있습니다.

## GPU 서버에서 워커 돌리기

원격 워커(실험 기능)를 쓰면 애플리케이션은 노트북이나 일반 서버에서 돌리고, Python 작업은 SSH로 접속할 수 있는 GPU 머신에서 돌릴 수 있습니다. GPU 서버의 에이전트는 라이브러리와 같은 JAR이고, 연결은 SSH 터널을 거칩니다. 암호화와 로그인은 SSH가 맡습니다.

**1. GPU 서버에서** Java 17 이상을 준비하고, 작업 모듈을 디렉터리(여기서는 `tasks/`)에 넣은 뒤 에이전트를 띄웁니다. 토큰은 본인만 읽을 수 있는 파일에 둡니다.

```bash
curl -fLO https://repo1.maven.org/maven2/io/github/farmer0010/jpyrust/4.3.0/jpyrust-4.3.0.jar
umask 077 && openssl rand -hex 24 > ~/.jpyrust-agent-token
JPYRUST_AGENT_TOKEN=$(cat ~/.jpyrust-agent-token) \
  java -jar jpyrust-4.3.0.jar agent --instance detector --module-dir tasks --extras vision --torch auto --workers 2
```

처음 띄울 때는 `setup`처럼 Python을 내려받고 패키지를 설치하며, 준비되면 `Agent listening on /127.0.0.1:7070`을 출력합니다. SSH 세션이 끊겨도 계속 돌도록 `tmux` 안에서 띄우거나 systemd 서비스로 등록합니다.

```ini
# /etc/systemd/system/jpyrust-agent.service
[Service]
User=you
WorkingDirectory=/home/you/app
EnvironmentFile=/home/you/.jpyrust-agent.env
ExecStart=/usr/bin/java -jar /home/you/app/jpyrust-4.3.0.jar agent --instance detector --module-dir tasks --extras vision --torch auto --workers 2
Restart=on-failure

[Install]
WantedBy=multi-user.target
```

`~/.jpyrust-agent.env`(권한 600)에 `JPYRUST_AGENT_TOKEN=...`을 적고 `sudo systemctl enable --now jpyrust-agent`를 실행합니다.

**2. 내 머신에서** 포트를 포워딩합니다. `ServerAliveInterval`은 끊긴 연결을 1분 안에 알아차리게 하고, `ExitOnForwardFailure`는 로컬 포트가 이미 쓰이고 있으면 바로 종료하게 합니다.

```bash
ssh -N -o ServerAliveInterval=15 -o ServerAliveCountMax=3 -o ExitOnForwardFailure=yes \
    -L 7070:127.0.0.1:7070 you@gpu-server
```

**3. 애플리케이션에서** 서버의 토큰을 `JPYRUST_REMOTE_TOKEN`에 넣고 터널의 로컬 쪽에 연결합니다.

```java
try (JPyRustBridge bridge = new JPyRustBridge("detector")
        .remote("127.0.0.1:7070", System.getenv("JPYRUST_REMOTE_TOKEN"))) {
    bridge.initialize();
    byte[] boxes = bridge.call("DETECT", image, "");
}
```

Spring Boot 스타터에서는 `jpyrust.remote=127.0.0.1:7070`, `jpyrust.remote-token=${JPYRUST_REMOTE_TOKEN}`을 설정합니다.

- **양쪽의 JPyRust 버전을 맞추세요.** 에이전트는 다른 프로토콜 버전의 클라이언트를 거부합니다.
- **작업은 서버에 둡니다.** 작업 모듈을 import하고 requirements를 설치하는 것은 에이전트이고, 클라이언트는 작업 이름만 알면 됩니다.
- **덜 보내세요.** 호출마다 네트워크를 두 번 건넙니다. 큰 중간 배열은 `put`과 `callRef`로 서버에 남기고, 애플리케이션에 필요한 것만 `fetch`하세요.
- **느린 회선에서는 압축하세요.** 약 50Mbit/s보다 느리면 `remoteCompression(true)`(스타터: `jpyrust.remote-compression=true`)로 텍스트, JSON, 이미지가 더 빨리 건너갑니다. 10Mbit/s에서 1MB JSON이 3.2배 빨리 돌아왔습니다. 빠른 회선에서는 양쪽 CPU 시간만 들므로 끄세요([측정](BENCHMARKS.md#compressing-remote-calls-on-a-slow-link-experiment-e3)).
- **`Could not reach the agent`**: 터널이 떠 있지 않거나 에이전트가 아직 시작 중입니다. **`wrong token`**: 클라이언트와 에이전트의 토큰이 다릅니다. **`No reply from the agent`**(`WorkerTimeoutException`): 에이전트가 응답을 멈췄습니다. 터널과 에이전트 로그를 확인하고, 작업이 길면 클라이언트에도 에이전트와 같은 `timeouts(...)`를 주세요.

## 벤치마크 직접 돌려보기

벤치마크는 실제 Python 워커를 대상으로 하는 JMH 측정이며, mock이나 하드코딩한 수치는 없습니다.

```bash
./gradlew :benchmarks:jmh                                   # 약 7분, 결과는 benchmarks/build/results/jmh/results.json
./gradlew :benchmarks:jmh -PjmhIncludes=CallLatencyBenchmark   # 클래스 하나만
```

각 벤치마크가 무엇을 재는지, Apple M5에서의 수치, in-process 비교를 위해 Jep을 넣는 방법은 [BENCHMARKS.md](BENCHMARKS.md)에 있습니다.

## Python 작업 디버깅

작업은 별도의 Python 프로세스에서 돌기 때문에 Java 디버거는 그 안에서 멈추지 않습니다. [debugpy](https://github.com/microsoft/debugpy)로 워커에 Python 디버거를 붙이세요. requirements에 `debugpy`를 넣고, 환경변수가 있을 때만 모듈을 불러올 때 시작합니다.

```python
import os

from jpyrust import task

if os.environ.get("JPYRUST_DEBUGPY"):
    import debugpy

    debugpy.listen(("127.0.0.1", int(os.environ["JPYRUST_DEBUGPY"])))
```

애플리케이션을 `JPYRUST_DEBUGPY=5678`로 실행하면(워커는 JVM의 환경변수를 물려받습니다) VS Code에서 아래와 같은 launch 설정으로, 또는 다른 Debug Adapter Protocol 클라이언트로 붙어 작업 파일에 중단점을 걸 수 있습니다.

```json
{ "name": "Attach to JPyRust worker", "type": "debugpy", "request": "attach", "connect": { "host": "127.0.0.1", "port": 5678 } }
```

- **작업 타임아웃을 늘리세요.** 중단점에서 멈춰 있는 동안에도 호출의 타임아웃은 흐르고, 만료되면 워커가 종료됩니다. 디버깅할 때는 길게 잡으세요.

```java
new JPyRustBridge("app")
        .requirements(Path.of("requirements.txt"))
        .moduleDir(Path.of("tasks"))
        .timeouts(Duration.ofMinutes(10), Duration.ofHours(1));
```

- **워커는 하나만 쓰세요.** 워커 프로세스마다 모듈을 불러와 같은 포트를 열려고 하므로 `workers(1)`(기본값)로 두세요.
- **다음 시작에서 `Address already in use`가 나면** 이전 실행의 debugpy adapter가 아직 포트를 잡고 있는 것입니다. 워커가 멈출 때 디버거가 붙어 있었으면 adapter가 워커보다 오래 남을 수 있습니다. 그 `debugpy/adapter` 프로세스를 끝내거나 다른 포트를 쓰세요.
- debugpy가 stderr에 frozen modules 경고를 내지만 작업 파일의 중단점에는 영향이 없고, `PYDEVD_DISABLE_FILE_VALIDATION=1`로 끌 수 있습니다.

## 문제 해결

자주 발생하는 문제(네이티브 라이브러리를 못 찾음, Windows 공유 메모리 권한, Python 의존성 문제)와 해결법은 [메인 README](README_KR.md)의 **설정 및 문제 해결** 섹션을 참고하세요.
