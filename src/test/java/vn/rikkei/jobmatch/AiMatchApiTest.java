package vn.rikkei.jobmatch;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class AiMatchApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final AtomicInteger requestCount = new AtomicInteger();
    private static volatile String reply = "{\"skills\":[\"Java\"],\"level\":\"FRESHER\",\"matches\":[]}";
    private static volatile int responseStatus = 200;
    private static volatile String lastRequest;
    private static volatile String lastAuthorization;
    private static HttpServer fakeLlm;

    @DynamicPropertySource
    static void configureLlm(DynamicPropertyRegistry registry) throws Exception {
        fakeLlm = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        fakeLlm.createContext("/chat/completions", exchange -> {
            requestCount.incrementAndGet();
            lastRequest = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
            byte[] body = JSON.writeValueAsBytes(Map.of("choices", List.of(Map.of("message",
                    Map.of("role", "assistant", "content", reply)))));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        fakeLlm.start();
        registry.add("llm.base-url", () -> "http://localhost:" + fakeLlm.getAddress().getPort());
        registry.add("llm.api-key", () -> "test-key");
        registry.add("llm.model", () -> "test-model");
        registry.add("llm.timeout-seconds", () -> "2");
    }

    @Autowired
    private MockMvc mvc;

    @AfterAll
    static void stopFakeLlm() {
        if (fakeLlm != null) {
            fakeLlm.stop(0);
        }
    }

    @Test
    void mapsOnlyKnownOpenJobsAndSanitizesModelOutput() throws Exception {
        reply = """
                Extra text before JSON:
                ```json
                {"skills":[" Java ","java"," Spring Boot "],"level":"fresher","matches":[
                {"jobId":99999,"score":99,"reason":"invented"},
                {"jobId":4,"score":100,"reason":"closed"},
                {"jobId":1,"score":85.6,"reason":"Java fit"},
                {"jobId":2,"score":102.2,"reason":"React fit"},
                {"jobId":1,"score":100,"reason":"duplicate"}]}
                ```
                Extra text after JSON.
                """;
        String cv = "I am a final year student with six months of Java and Spring Boot experience.";
        int before = requestCount.get();
        mvc.perform(post("/api/ai/match")
                        .contentType("application/json")
                        .content(JSON.writeValueAsString(Map.of("cv", cv, "limit", 2))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skills.length()").value(2))
                .andExpect(jsonPath("$.skills[0]").value("Java"))
                .andExpect(jsonPath("$.level").value("FRESHER"))
                .andExpect(jsonPath("$.model").value("test-model"))
                .andExpect(jsonPath("$.matches.length()").value(2))
                .andExpect(jsonPath("$.matches[0].jobId").value(2))
                .andExpect(jsonPath("$.matches[0].score").value(100))
                .andExpect(jsonPath("$.matches[0].title").value("Fresher Frontend React"))
                .andExpect(jsonPath("$.matches[1].jobId").value(1))
                .andExpect(jsonPath("$.matches[1].score").value(86));
        if (requestCount.get() != before + 1) {
            throw new AssertionError("Expected one fake LLM request");
        }
        JsonNode sent = JSON.readTree(lastRequest);
        if (!"test-model".equals(sent.path("model").asText())
                || sent.path("messages").size() != 2
                || !"system".equals(sent.path("messages").get(0).path("role").asText())
                || !"user".equals(sent.path("messages").get(1).path("role").asText())
                || !sent.path("messages").get(1).path("content").asText().contains(cv)
                || !sent.path("messages").get(1).path("content").asText().contains("Rikkei Soft")
                || sent.path("messages").get(1).path("content").asText().contains("\"id\":4")
                || sent.path("messages").get(0).path("content").asText().contains(cv)
                || !"Bearer test-key".equals(lastAuthorization)) {
            throw new AssertionError("Unexpected Chat Completions request");
        }
    }

    @Test
    void retriesMalformedOutputOnceThenReturnsAiBadOutput() throws Exception {
        reply = "not json";
        int before = requestCount.get();
        mvc.perform(post("/api/ai/match")
                        .contentType("application/json")
                        .content("{\"cv\":\"A sufficiently long CV with experience in Java and Spring Boot development.\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("AI_BAD_OUTPUT"));
        if (requestCount.get() != before + 2) {
            throw new AssertionError("Expected exactly two fake LLM requests");
        }
    }

    @Test
    void invalidInputDoesNotCallLlm() throws Exception {
        int before = requestCount.get();
        mvc.perform(post("/api/ai/match")
                        .contentType("application/json")
                        .content("{\"cv\":\"   \",\"limit\":6}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        if (requestCount.get() != before) {
            throw new AssertionError("Invalid input must not call LLM");
        }
    }

    @Test
    void providerHttpErrorReturnsAiUnavailable() throws Exception {
        responseStatus = 503;
        try {
            mvc.perform(post("/api/ai/match")
                            .contentType("application/json")
                            .content("{\"cv\":\"A sufficiently long CV with experience in Java and Spring Boot development.\"}"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.error").value("AI_UNAVAILABLE"));
        } finally {
            responseStatus = 200;
        }
    }

    @Test
    void unknownAndNullLevelsAreReturnedAsNull() throws Exception {
        for (String level : List.of("null", "\"EXPERT\"")) {
            reply = "{\"skills\":[],\"level\":" + level + ",\"matches\":[]}";
            String response = mvc.perform(post("/api/ai/match")
                            .contentType("application/json")
                            .content("{\"cv\":\"A sufficiently long CV with experience in Java and Spring Boot development.\"}"))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            if (!JSON.readTree(response).path("level").isNull()) {
                throw new AssertionError("Invalid level should be normalized to null");
            }
        }
    }
}
