package example;

import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@SpringBootApplication
@RestController
public class RagApplication {

    static final List<String> NOTES = List.of(
            "JPyRust downloads CPython 3.12 by default; pythonVersion(\"3.11\"), \"3.13\", \"3.14\" or \"3.14t\" picks another.",
            "The embedding extra turns texts into unit-length vectors with the model set in jpyrust.embedding-model.",
            "A task that runs longer than jpyrust.task-timeout, 300 seconds by default, kills and restarts its worker.",
            "workers(4) starts four Python processes; threads(4) runs four calls at once inside one process.",
            "Payloads over 256 MB go through files instead of shared memory.");

    private final VectorStore store;
    private final ChatClient chat;

    public RagApplication(VectorStore store, ChatClient.Builder chat) {
        this.store = store;
        this.chat = chat.defaultAdvisors(QuestionAnswerAdvisor.builder(store)
                .searchRequest(SearchRequest.builder().topK(2).build())
                .promptTemplate(new PromptTemplate("""
                        Answer the question in one or two sentences, using only these notes.

                        Notes:
                        {question_answer_context}

                        Question: {query}"""))
                .build()).build();
    }

    public static void main(String[] args) {
        SpringApplication.run(RagApplication.class, args);
    }

    @Bean
    static VectorStore vectorStore(EmbeddingModel embeddings) {
        SimpleVectorStore store = SimpleVectorStore.builder(embeddings).build();
        store.add(NOTES.stream().map(Document::new).toList());
        return store;
    }

    @PostMapping("/docs")
    public void add(@RequestBody String text) {
        store.add(List.of(new Document(text)));
    }

    @GetMapping("/search")
    public List<Map<String, Object>> search(@RequestParam String q) {
        return store.similaritySearch(SearchRequest.builder().query(q).topK(2).build()).stream()
                .map(d -> Map.<String, Object>of("score", d.getScore(), "text", d.getText()))
                .toList();
    }

    @GetMapping("/ask")
    public String ask(@RequestParam String q) {
        return chat.prompt(q).call().content();
    }
}
