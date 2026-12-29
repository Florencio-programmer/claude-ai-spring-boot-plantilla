package pl.piomin.services.config;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Blocks a client IP for a minute after too many requests rejected with 401. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class FailedAuthLimiter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(FailedAuthLimiter.class);
    private static final Duration WINDOW = Duration.ofSeconds(60);

    private final Map<String, Failures> failures = new ConcurrentHashMap<>();
    private final int maxAttempts;

    public FailedAuthLimiter(@Value("${app.security.max-failed-attempts:10}") int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public void reset() {
        failures.clear();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String ip = request.getRemoteAddr();
        Failures current = failures.get(ip);
        if (current != null && current.count() >= maxAttempts && !current.expired()) {
            log.warn("Request rejected status=429 method={} path={}", request.getMethod(), request.getRequestURI());
            response.setStatus(429);
            response.setHeader("Retry-After", String.valueOf(WINDOW.toSeconds()));
            return;
        }
        chain.doFilter(request, response);
        if (response.getStatus() == HttpServletResponse.SC_UNAUTHORIZED) {
            failures.merge(ip, new Failures(1, Instant.now()),
                    (old, first) -> old.expired() ? first : new Failures(old.count() + 1, first.since()));
        }
    }

    private record Failures(int count, Instant since) {

        boolean expired() {
            return since.plus(WINDOW).isBefore(Instant.now());
        }
    }
}
