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
- [벤치마크 직접 돌려보기](#벤치마크-직접-돌려보기)
- [Python 작업 디버깅](#python-작업-디버깅)
- [문제 해결](#문제-해결)

## 요구 사항

| 항목 | 요구 사항 |
| :--- | :--- |
| Java | 17 이상 |
| 플랫폼 | Windows, macOS, Linux (x86_64) |
| Python | 필요 없음. Windows·macOS·Linux 모두 첫 실행 때 체크섬 검증된 포터블 CPython(python-build-standalone, 기본 3.12, `pythonVersion(...)`으로 3.11, 3.13, 3.14)을 내려받아 격리된 venv를 만듭니다. Alpine(musl)도 지원합니다. |
| Docker | glibc 이미지에서 동작합니다. 첫 실행 때 컨테이너 안으로 Python을 내려받습니다. |

## 설치

`build.gradle.kts`에 JitPack 저장소와 의존성을 추가하세요:

```kotlin
repositories {
    maven { url = uri("https://jitpack.io") }
}

dependencies {
    implementation("com.github.farmer0010.JPyRust:JPyRust:v3.5.1")
}
```

## 기본 사용법

```java
import com.jpyrust.JPyRustBridge;
import java.nio.ByteBuffer;

public class VisionService {
    public void detect(byte[] jpegBytes) {
        JPyRustBridge bridge = new JPyRustBridge("cam1");
        bridge.initialize(); // ~/.jpyrust/cam1 에 워커 프로세스 생성

        ByteBuffer buf = ByteBuffer.allocateDirect(jpegBytes.length);
        buf.put(jpegBytes);
        buf.flip();

        byte[] result = bridge.processImage(buf, jpegBytes.length, 0, 0, 0);
        System.out.println(new String(result)); // {"detections": [...]}

        bridge.close();
    }
}
```

처음 써보시는 분들이 헷갈리기 쉬운 부분들:

- **`initialize()`는 처음 한 번만 느립니다.** 인스턴스 디렉터리별로 첫 호출에서 Python 환경을 구성하고(Windows는 임베디드 배포판, macOS/Linux는 venv) 의존성을 설치하는데, 네트워크/플랫폼에 따라 수 초에서 수 분까지 걸릴 수 있습니다. 이후 실행은 `~/.jpyrust/<instanceId>/`의 `.installed` 마커를 보고 재사용해서 빠릅니다.
- **`processImage`는 인코딩된 이미지**(JPEG/PNG 바이트, 즉 `.jpg` 파일을 그대로 읽거나 `ImageIO`/OpenCV `imencode`로 만든 바이트)를 기대합니다. 원본 픽셀 배열이 아닙니다. 내부적으로 OpenCV `imdecode`로 디코딩하기 때문에 이 태스크에서는 `width`/`height`/`channels` 인자가 실제로 쓰이지 않습니다 — 모르면 `0`을 넘기셔도 됩니다.
- **`ByteBuffer`는 반드시 direct 버퍼**(`ByteBuffer.allocateDirect(...)`)여야 합니다 — 네이티브 쪽이 원시 메모리 주소로 직접 읽기 때문입니다.
- **다 쓰면 항상 `close()`를 호출**하세요. 안 그러면 상시 대기 중인 Python 워커 프로세스가 백그라운드에 계속 남아있습니다.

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

각 태스크 종류는 `JPyRustBridge`에 각자의 public 메서드가 있습니다. 내부적으로는 전부 같은 네이티브 `executeTask` 호출을 거치고, 상시 대기 데몬이 태스크 이름으로 분기합니다.

### YOLO 객체 탐지

```java
byte[] result = bridge.processImage(directBuffer, length, width, height, channels);
// -> {"detections": [{"bbox": [x, y, w, h], "label": "person", "score": 0.87}, ...]}
```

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
- 세 플랫폼 모두 대응하는 네이티브 라이브러리(`jpyrust.dll` / `jpyrust.dylib` / `jpyrust.so`)가 JAR 안에 들어있습니다 — 배포된 아티팩트를 쓸 때는 직접 빌드할 필요가 없습니다.

## Docker 이미지에 Python 미리 준비하기

첫 `initialize()`는 CPython을 내려받고 pip로 의존성을 설치합니다. 몇 초에서 몇 분이 걸리고 네트워크가 필요합니다. 이미지를 빌드할 때 JPyRust JAR의 `setup`을 실행해 두면 컨테이너는 모든 것이 준비된 상태로 시작합니다.

```dockerfile
FROM eclipse-temurin:21-jre
RUN useradd --create-home app
ADD --chmod=644 https://repo1.maven.org/maven2/io/github/farmer0010/jpyrust/3.5.1/jpyrust-3.5.1.jar /opt/jpyrust.jar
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

## 벤치마크 직접 돌려보기

이 레포에는 실제로 돌아가는 실측 레이턴시 벤치마크가 포함되어 있습니다.

```bash
./gradlew :java-api:compileTestJava
java -cp java-api/build/classes/java/main:java-api/build/classes/java/test:java-api/build/resources/main \
     com.jpyrust.LatencyBenchmark
```

`sample.png`에 대해 실제 YOLOv8n 추론을 돌려서, 매번 새로 띄우는 콜드 Python subprocess와 상시 대기 SHMEM 데몬을 비교합니다. 어떤 수치가 나오고 왜 그런 모양인지는 README의 [성능 벤치마크 섹션](README_KR.md#-성능-벤치마크)을 참고하세요.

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
