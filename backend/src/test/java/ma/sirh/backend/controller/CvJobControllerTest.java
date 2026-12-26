package ma.sirh.backend.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ma.sirh.backend.service.CandidateImportService;
import ma.sirh.backend.entity.Candidate;
import ma.sirh.backend.repository.CandidateRepository;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@org.springframework.security.test.context.support.WithMockUser(authorities = "SCOPE_conseiller")
class CvJobControllerTest {
    private static final AtomicReference<String> mode = new AtomicReference<>("up");
    private static volatile CountDownLatch entered = new CountDownLatch(1);
    private static volatile CountDownLatch release = new CountDownLatch(1);
    private static final AtomicInteger pdfSequence = new AtomicInteger();
    private static final AtomicInteger analyzeCalls = new AtomicInteger();
    private static final HttpServer fastApi = startServer();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @MockitoBean CandidateImportService importer;
    @MockitoBean CandidateRepository candidates;
    @MockitoBean ma.sirh.backend.service.CvFactPersistenceService cvFactPersistenceService;
    @MockitoBean ma.sirh.backend.service.CandidateQueryService candidateQueryService;
    @MockitoBean ma.sirh.backend.service.CandidateSearchService candidateSearchService;
    @MockitoBean ma.sirh.backend.service.VerifiedSearchService verifiedSearchService;
    @MockitoBean ma.sirh.backend.service.ConseillerAuthService conseillerAuthService;

    private static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(Executors.newCachedThreadPool());
            server.createContext("/analyze-pdf", exchange -> {
                analyzeCalls.incrementAndGet();
                String current = mode.get();
                byte[] incoming = exchange.getRequestBody().readAllBytes();
                if (!exchange.getRequestMethod().equals("POST") || !new String(incoming, StandardCharsets.ISO_8859_1).contains("%PDF-")) {
                    exchange.sendResponseHeaders(400, -1);
                    exchange.close();
                    return;
                }
                if ("blocked".equals(current)) {
                    entered.countDown();
                    try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                    }
                }
                if ("slow".equals(current)) {
                    try { Thread.sleep(800); } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                    }
                }
                int code = "error".equals(current) ? 503 : 200;
                byte[] body = (code == 200
                        ? "{\"profile\":{\"name\":\"Nora\",\"extraction_v2\":{\"schema_version\":\"cv_v2.1\",\"model\":\"deepseek/deepseek-v4.1-flash-1214\",\"draft\":{\"name\":{\"text\":\"Nora\",\"block_id\":1}},\"normalized\":{\"version\":\"1\"}}}}"
                        : "{\"detail\":\"unavailable\"}")
                        .getBytes(StandardCharsets.UTF_8);
                try {
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(code, body.length);
                    exchange.getResponseBody().write(body);
                } catch (IOException ignored) {
                    // A timed-out caller can close before the delayed reply.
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
        registry.add("ai.service.cv-timeout-ms", () -> 300);
    }

    @AfterAll
    static void stopServer() {
        fastApi.stop(0);
    }

    private MockMultipartFile pdf() {
        return pdf("%PDF-1.4 test " + pdfSequence.incrementAndGet());
    }

    private MockMultipartFile pdf(String content) {
        return new MockMultipartFile("file", "cv.pdf", "application/pdf", content.getBytes(StandardCharsets.UTF_8));
    }

    private UUID submit() throws Exception {
        return submit(pdf());
    }

    private UUID submit(MockMultipartFile file) throws Exception {
        String json = mvc.perform(multipart("/api/cv/jobs").file(file))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(mapper.readTree(json).get("jobId").asText());
    }

    private JsonNode awaitTerminal(UUID id) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            String json = mvc.perform(get("/api/cv/jobs/{id}", id)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            JsonNode job = mapper.readTree(json);
            if ("SUCCEEDED".equals(job.get("status").asText()) || "FAILED".equals(job.get("status").asText())) return job;
            Thread.sleep(20);
        }
        throw new AssertionError("Job did not finish");
    }

    @Test
    void importsPdfAndStoresJson() throws Exception {
        mode.set("up");
        when(importer.save(any(), any(), any())).thenReturn(42L);
        UUID id = submit();
        JsonNode job = awaitTerminal(id);
        assertEquals("SUCCEEDED", job.get("status").asText());
        assertEquals(42L, job.get("candidateId").asLong());
        assertEquals("cv_v2.1", job.get("result").get("schema_version").asText());
        assertEquals("Nora", job.get("result").get("draft").get("name").get("text").asText());
    }

    @Test
    void failedPersistenceReportsFailedJob() throws Exception {
        mode.set("up");
        when(importer.save(any(), any(), any())).thenThrow(new IllegalStateException("persist failed"));
        assertEquals("FAILED", awaitTerminal(submit()).get("status").asText());
    }

    @Test
    void reportsFastApiErrorAndTimeout() throws Exception {
        mode.set("error");
        assertEquals("FAILED", awaitTerminal(submit()).get("status").asText());
        mode.set("slow");
        JsonNode timedOut = awaitTerminal(submit());
        assertEquals("FAILED", timedOut.get("status").asText());
        assertTrue(timedOut.get("error").asText().contains("Délai"));
    }

    @Test
    void boundsQueueAndReportsPending() throws Exception {
        mode.set("blocked");
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        var ids = new ArrayList<UUID>();
        try {
            ids.add(submit());
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            for (int i = 0; i < 8; i++) ids.add(submit());
            mvc.perform(get("/api/cv/jobs/{id}", ids.get(8)))
                    .andExpect(jsonPath("$.status").value("PENDING"));
            mvc.perform(multipart("/api/cv/jobs").file(pdf()))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.error").value("File d'attente IA pleine"));
        } finally {
            release.countDown();
        }
        mode.set("up");
        for (UUID id : ids) assertEquals("SUCCEEDED", awaitTerminal(id).get("status").asText());
    }

    @Test
    void identicalPdfWhileProcessingReusesJobWithoutSecondAiCall() throws Exception {
        mode.set("blocked");
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        MockMultipartFile file = pdf();
        int before = analyzeCalls.get();
        UUID first;
        try {
            first = submit(file);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            String response = mvc.perform(multipart("/api/cv/jobs").file(file))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.alreadyProcessing").value(true))
                    .andReturn().getResponse().getContentAsString();
            assertEquals(first.toString(), mapper.readTree(response).get("jobId").asText());
            assertEquals(before + 1, analyzeCalls.get());
        } finally {
            release.countDown();
        }
        mode.set("up");
        assertEquals("SUCCEEDED", awaitTerminal(first).get("status").asText());
    }

    @Test
    void completedPdfReturnsCandidateWithoutCallingAi() throws Exception {
        mode.set("up");
        Candidate existing = new Candidate();
        existing.id = 42L;
        when(candidates.findByPdfSha256(any())).thenReturn(Optional.of(existing));
        int before = analyzeCalls.get();
        mvc.perform(multipart("/api/cv/jobs").file(pdf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.candidateId").value(42))
                .andExpect(jsonPath("$.alreadyImported").value(true));
        assertEquals(before, analyzeCalls.get());
    }

    @Test
    void failedPdfCanBeRetriedWithSameBytes() throws Exception {
        MockMultipartFile file = pdf();
        mode.set("error");
        UUID first = submit(file);
        assertEquals("FAILED", awaitTerminal(first).get("status").asText());
        mode.set("up");
        UUID second = submit(file);
        assertTrue(!first.equals(second));
        assertEquals("SUCCEEDED", awaitTerminal(second).get("status").asText());
    }

    @Test
    void rejectsInvalidUploadsAndUnknownJob() throws Exception {
        mvc.perform(multipart("/api/cv/jobs").file(new MockMultipartFile("file", "cv.pdf", "application/pdf", "invalid".getBytes())))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/cv/jobs").file(new MockMultipartFile("file", "cv.pdf", "application/pdf", new byte[10 * 1024 * 1024 + 1])))
                .andExpect(status().isPayloadTooLarge());
        mvc.perform(get("/api/cv/jobs/{id}", UUID.randomUUID())).andExpect(status().isNotFound());
    }
}
