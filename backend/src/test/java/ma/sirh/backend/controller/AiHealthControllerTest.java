package ma.sirh.backend.controller;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ma.sirh.backend.service.CandidateImportService;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AiHealthControllerTest {
    @MockitoBean CandidateImportService importer;
    @MockitoBean ma.sirh.backend.repository.CandidateRepository candidates;
    @MockitoBean ma.sirh.backend.service.CvFactPersistenceService cvFactPersistenceService;
    @MockitoBean ma.sirh.backend.service.CandidateQueryService candidateQueryService;
    @MockitoBean ma.sirh.backend.service.CandidateSearchService candidateSearchService;
    @MockitoBean ma.sirh.backend.service.VerifiedSearchService verifiedSearchService;
    @MockitoBean ma.sirh.backend.service.ConseillerAuthService conseillerAuthService;
    private static final AtomicReference<String> mode = new AtomicReference<>("up");
    private static final HttpServer fastApi = startServer();

    @Autowired MockMvc mvc;

    private static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/health", exchange -> {
                if ("disconnect".equals(mode.get())) {
                    exchange.close();
                    return;
                }
                if ("slow".equals(mode.get())) {
                    try { Thread.sleep(800); } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                    }
                }
                int code = "error".equals(mode.get()) ? 503 : 200;
                byte[] body = (code == 200 ? "{\"status\":\"UP\"}" : "{\"status\":\"DOWN\"}")
                        .getBytes(StandardCharsets.UTF_8);
                try {
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(code, body.length);
                    exchange.getResponseBody().write(body);
                } catch (IOException ignored) {
                    // The timeout test closes the client connection before the delayed reply.
                } finally {
                    exchange.close();
                }
            });
            server.start();
            return server;
        } catch (IOException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("ai.service.url", () -> "http://127.0.0.1:" + fastApi.getAddress().getPort());
        registry.add("ai.service.timeout-ms", () -> 300);
    }

    @AfterAll
    static void stopServer() {
        fastApi.stop(0);
    }

    @Test
    void reportsFastApiUp() throws Exception {
        mode.set("up");
        mvc.perform(get("/api/ai/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void reportsFastApiHttpFailure() throws Exception {
        mode.set("error");
        mvc.perform(get("/api/ai/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"))
                .andExpect(jsonPath("$.detail").value("FastAPI indisponible"));
    }

    @Test
    void reportsTimeout() throws Exception {
        mode.set("slow");
        mvc.perform(get("/api/ai/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("Délai de réponse FastAPI dépassé"));
    }

    @Test
    void reportsConnectionFailure() throws Exception {
        mode.set("disconnect");
        mvc.perform(get("/api/ai/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("FastAPI indisponible"));
    }
}
