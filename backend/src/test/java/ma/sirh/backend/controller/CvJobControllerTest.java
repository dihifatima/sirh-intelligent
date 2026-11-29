package ma.sirh.backend.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ma.sirh.backend.service.CandidateImportService;
import ma.sirh.backend.service.CandidateEmbeddingIndexer;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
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
    private static final HttpServer fastApi = startServer();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JwtEncoder encoder;
    @MockitoBean CandidateImportService importer;
    @MockitoBean CandidateEmbeddingIndexer indexer;
    @MockitoBean ma.sirh.backend.service.CandidateQueryService candidateQueryService;
    @MockitoBean ma.sirh.backend.service.CandidateSearchService candidateSearchService;
    @MockitoBean ma.sirh.backend.service.CandidateSemanticSearchService candidateSemanticSearchService;
    @MockitoBean ma.sirh.backend.service.CandidateMatchService candidateMatchService;
    @MockitoBean ma.sirh.backend.service.ConseillerAuthService conseillerAuthService;

    private static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(Executors.newCachedThreadPool());
            server.createContext("/extract-pdf", exchange -> {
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
                byte[] body = (code == 200 ? "{\"extraction\":{\"skills\":[\"Java\"]}}" : "{\"detail\":\"unavailable\"}")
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
        return new MockMultipartFile("file", "cv.pdf", "application/pdf", "%PDF-1.4 test".getBytes(StandardCharsets.UTF_8));
    }

    private UUID submit() throws Exception {
        String json = mvc.perform(multipart("/api/cv/jobs").file(pdf()))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(mapper.readTree(json).get("jobId").asText());
    }

    @Test
    void recruiterCvRoutesRequireValidJwtWithConseillerScope() throws Exception {
        UUID unknownId = UUID.randomUUID();
        mvc.perform(multipart("/api/cv/jobs").file(pdf()).with(anonymous()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/cv/jobs/{id}", unknownId).with(anonymous()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/cv/jobs/{id}", unknownId).with(anonymous())
                .header("Authorization", "Bearer " + jwt("sirh-backend", "reader", Instant.now().plusSeconds(60))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/cv/jobs/{id}", unknownId).with(anonymous())
                .header("Authorization", "Bearer " + jwt("sirh-backend", "conseiller", Instant.now().minusSeconds(60))))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/cv/jobs/{id}", unknownId).with(anonymous())
                .header("Authorization", "Bearer " + jwt("other-issuer", "conseiller", Instant.now().plusSeconds(60))))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/cv/jobs/{id}", unknownId).with(anonymous())
                .header("Authorization", "Bearer " + jwt("sirh-backend", "conseiller", Instant.now().plusSeconds(60))))
                .andExpect(status().isNotFound());
    }

    private String jwt(String issuer, String scope, Instant expiresAt) {
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(issuer).subject("test-conseiller")
                .issuedAt(expiresAt.minusSeconds(120)).expiresAt(expiresAt).claim("scope", scope).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    @Test
    void anonymousReceiptExposesOnlyPublicJobStatus() throws Exception {
        var anonymous = org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous();
        mode.set("up");
        when(importer.save(any(), any())).thenReturn(43L);
        UUID privateId = submit();
        awaitTerminal(privateId);
        mvc.perform(get("/api/public/cv/jobs/{id}", privateId).with(anonymous)).andExpect(status().isNotFound());
        var response = mvc.perform(multipart("/api/public/cv/jobs").file(pdf()).with(anonymous))
                .andExpect(status().isAccepted()).andReturn().getResponse();
        UUID receipt = UUID.fromString(mapper.readTree(response.getContentAsString()).get("jobId").asText());
        awaitTerminal(receipt);
        var publicResponse = mvc.perform(get("/api/public/cv/jobs/{id}", receipt).with(anonymous))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Cache-Control", "no-store"))
                .andReturn().getResponse();
        assertEquals(mapper.readTree("{\"status\":\"SUCCEEDED\"}"), mapper.readTree(publicResponse.getContentAsString()));
        mvc.perform(get("/api/cv/jobs/{id}", receipt).with(anonymous)).andExpect(status().isUnauthorized());
        verify(indexer, org.mockito.Mockito.timeout(1000).times(2)).enqueue(43L);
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
        when(importer.save(any(), any())).thenReturn(42L);
        UUID id = submit();
        JsonNode job = awaitTerminal(id);
        assertEquals("SUCCEEDED", job.get("status").asText());
        assertEquals(42L, job.get("candidateId").asLong());
        verify(indexer, org.mockito.Mockito.timeout(1000)).enqueue(42L);
        assertEquals("Java", job.get("result").get("extraction").get("skills").get(0).asText());
    }

    @Test
    void failedPersistenceDoesNotQueueEmbedding() throws Exception {
        mode.set("up");
        when(importer.save(any(), any())).thenThrow(new IllegalStateException("persist failed"));
        assertEquals("FAILED", awaitTerminal(submit()).get("status").asText());
        org.mockito.Mockito.verifyNoInteractions(indexer);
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
    void rejectsInvalidUploadsAndUnknownJob() throws Exception {
        mvc.perform(multipart("/api/cv/jobs").file(new MockMultipartFile("file", "cv.pdf", "application/pdf", "invalid".getBytes())))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/cv/jobs").file(new MockMultipartFile("file", "cv.pdf", "application/pdf", new byte[10 * 1024 * 1024 + 1])))
                .andExpect(status().isPayloadTooLarge());
        mvc.perform(get("/api/cv/jobs/{id}", UUID.randomUUID())).andExpect(status().isNotFound());
    }
}
