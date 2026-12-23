package ma.sirh.backend.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import ma.sirh.backend.service.RequestRateLimiter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Applies per-user rate limits and a global concurrency cap to the expensive
 * endpoints. Keys are derived from the authenticated JWT subject, never from
 * client-supplied forwarding headers.
 */
@Component
public class RateLimitInterceptor implements HandlerInterceptor {
    private static final String AI_CONCURRENCY_ATTRIBUTE = RateLimitInterceptor.class.getName() + ".aiUser";

    private final ObjectMapper mapper;
    private final boolean enabled;
    private final RequestRateLimiter limiter;
    private final int searchMax;
    private final long searchWindow;
    private final int cvMax;
    private final long cvWindow;
    private final int readMax;
    private final long readWindow;
    private final Semaphore globalAi;
    private final ConcurrentHashMap<String, AtomicInteger> userAi = new ConcurrentHashMap<>();

    public RateLimitInterceptor(ObjectMapper mapper,
            @Value("${security.rate-limit.enabled:true}") boolean enabled,
            @Value("${security.rate-limit.max-entries:20000}") int maxEntries,
            @Value("${security.rate-limit.search.max:10}") int searchMax,
            @Value("${security.rate-limit.search.window-seconds:60}") long searchWindow,
            @Value("${security.rate-limit.cv.max:5}") int cvMax,
            @Value("${security.rate-limit.cv.window-seconds:60}") long cvWindow,
            @Value("${security.rate-limit.read.max:120}") int readMax,
            @Value("${security.rate-limit.read.window-seconds:60}") long readWindow,
            @Value("${security.rate-limit.ai.global-concurrency:3}") int aiConcurrency) {
        this.mapper = mapper;
        this.enabled = enabled;
        this.limiter = new RequestRateLimiter(maxEntries, java.time.Clock.systemUTC());
        this.searchMax = Math.max(1, searchMax);
        this.searchWindow = Math.max(1, searchWindow);
        this.cvMax = Math.max(1, cvMax);
        this.cvWindow = Math.max(1, cvWindow);
        this.readMax = Math.max(1, readMax);
        this.readWindow = Math.max(1, readWindow);
        this.globalAi = new Semaphore(Math.max(1, aiConcurrency), true);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!enabled) return true;
        Rule rule = rule(request.getMethod(), request.getRequestURI());
        if (rule == null) return true;

        String user = userKey(request);
        long wait = limiter.acquire(rule.name + ":" + user, rule.max, rule.windowSeconds);
        if (wait > 0) {
            reject(response, wait);
            return false;
        }
        if (rule.ai) {
            AtomicInteger active = userAi.computeIfAbsent(user, key -> new AtomicInteger());
            if (active.incrementAndGet() > 1) {
                active.decrementAndGet();
                reject(response, 1);
                return false;
            }
            if (!globalAi.tryAcquire()) {
                active.decrementAndGet();
                reject(response, 1);
                return false;
            }
            request.setAttribute(AI_CONCURRENCY_ATTRIBUTE, user);
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        Object user = request.getAttribute(AI_CONCURRENCY_ATTRIBUTE);
        if (user instanceof String key) {
            AtomicInteger active = userAi.get(key);
            if (active != null) active.decrementAndGet();
            globalAi.release();
        }
    }

    private Rule rule(String method, String path) {
        if ("POST".equals(method) && "/api/candidates/search/verified".equals(path))
            return new Rule("ai-search", searchMax, searchWindow, true);
        if ("POST".equals(method) && "/api/cv/jobs".equals(path))
            return new Rule("cv-upload", cvMax, cvWindow, false);
        if ("POST".equals(method) && ("/api/enrichment/runs".equals(path) || path.startsWith("/api/enrichment/runs/")))
            return new Rule("enrichment", 2, 60, false);
        if ("POST".equals(method) && "/api/candidates/search".equals(path))
            return new Rule("search", readMax, readWindow, false);
        if ("GET".equals(method) && path.startsWith("/api/cv/jobs"))
            return new Rule("cv-read", readMax * 3, readWindow, false);
        if ("GET".equals(method) && path.startsWith("/api/candidates"))
            return new Rule("read", readMax, readWindow, false);
        return null;
    }

    private static String userKey(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()
                && authentication.getName() != null && !"anonymousUser".equals(authentication.getName()))
            return "user:" + authentication.getName();
        return "ip:" + request.getRemoteAddr();
    }

    private void reject(HttpServletResponse response, long retryAfter) throws java.io.IOException {
        response.setStatus(429);
        response.setHeader("Retry-After", Long.toString(Math.max(1, retryAfter)));
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        mapper.writeValue(response.getWriter(), Map.of("error", "Trop de requêtes. Réessayez plus tard."));
    }

    private record Rule(String name, int max, long windowSeconds, boolean ai) {}
}
