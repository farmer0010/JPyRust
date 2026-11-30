package example;

import com.jpyrust.spring.JPyRustTemplate;
import java.util.stream.Stream;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;

@SpringBootApplication
@RestController
public class SentimentApplication {

    private static final MediaType EVENT_STREAM = MediaType.parseMediaType("text/event-stream;charset=UTF-8");

    private final JPyRustTemplate python;
    private final TaskExecutor executor;

    public SentimentApplication(JPyRustTemplate python, TaskExecutor executor) {
        this.python = python;
        this.executor = executor;
    }

    public static void main(String[] args) {
        SpringApplication.run(SentimentApplication.class, args);
    }

    @PostMapping(value = "/sentiment", produces = MediaType.APPLICATION_JSON_VALUE)
    public String sentiment(@RequestBody String text) {
        return python.call("SENTIMENT", text);
    }

    // ResponseBodyEmitter sends each event as it is produced; Spring 7 ignores flush() on a StreamingResponseBody.
    @PostMapping(value = "/sentiment/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<ResponseBodyEmitter> sentimentStream(@RequestBody String text) {
        ResponseBodyEmitter emitter = new ResponseBodyEmitter();
        executor.execute(() -> {
            try (Stream<String> sentences = python.callStream("SENTENCES", text)) {
                for (String json : (Iterable<String>) sentences::iterator) {
                    emitter.send("data: " + json + "\n\n", EVENT_STREAM);
                }
                emitter.complete();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        });
        return ResponseEntity.ok().contentType(EVENT_STREAM).body(emitter);
    }
}
