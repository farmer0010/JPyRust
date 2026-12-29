package com.jpyrust.demo;

import com.jpyrust.JPyRustBridge;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/ai")
public class AIController {

    private final JPyRustBridge bridge;

    public AIController(JPyRustBridge bridge) {
        this.bridge = bridge;
    }

    @GetMapping("/chat")
    public Map<String, Object> chat(@RequestParam String message, @RequestParam int id) {
        return Map.of("status", "success", "python_response", "Text AI is under maintenance.");
    }

    @PostMapping("/nlp")
    public Map<String, Object> analyzeSentiment(@RequestBody String text) {
        String result = bridge.call("NLP_TEXTBLOB", text);
        return Map.of("result", result);
    }

    @PostMapping("/regression")
    public Map<String, Object> performRegression(@RequestBody String jsonPoints) {
        String result = bridge.call("REGRESSION", jsonPoints);
        return Map.of("result", result);
    }
}
