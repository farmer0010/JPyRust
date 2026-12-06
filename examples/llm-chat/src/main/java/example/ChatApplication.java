package example;

import com.jpyrust.spring.JPyRustTemplate;
import java.time.Duration;
import java.util.stream.Stream;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import reactor.core.publisher.Flux;

@SpringBootApplication
@RestController
public class ChatApplication {

    private static final MediaType EVENT_STREAM = MediaType.parseMediaType("text/event-stream;charset=UTF-8");

    private final JPyRustTemplate python;
    private final TaskExecutor executor;
    private final ChatClient chat;

    public ChatApplication(JPyRustTemplate python, TaskExecutor executor, ChatClient.Builder chat) {
        this.python = python;
        this.executor = executor;
        this.chat = chat.build();
    }

    public static void main(String[] args) {
        SpringApplication.run(ChatApplication.class, args);
    }

    // The body is a prompt, or {"messages": [...], "max_tokens": ..., "temperature": ...}. Each generated piece is one
    // event; a piece with line breaks spans several data lines, which SSE clients join with "\n". ResponseBodyEmitter
    // flushes every send (StreamingResponseBody in Spring 7 does not), so when the client disconnects the next send
    // fails, the stream is closed and the model stops generating.
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<ResponseBodyEmitter> chat(@RequestBody String request) {
        ResponseBodyEmitter emitter = new ResponseBodyEmitter(Duration.ofMinutes(10).toMillis());
        executor.execute(() -> {
            try (Stream<String> pieces = python.callStream("LLM", request)) {
                for (String piece : (Iterable<String>) pieces::iterator) {
                    String data = piece.replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\ndata: ");
                    emitter.send("data: " + data + "\n\n", EVENT_STREAM);
                }
                emitter.complete();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        });
        return ResponseEntity.ok().contentType(EVENT_STREAM).body(emitter);
    }

    // The same model through Spring AI: the starter's ChatModel backs ChatClient, and each piece is one event.
    @GetMapping(value = "/ask", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> ask(@RequestParam String q) {
        return chat.prompt(q).stream().content();
    }
}
