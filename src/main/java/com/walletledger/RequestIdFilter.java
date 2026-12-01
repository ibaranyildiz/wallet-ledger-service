package com.walletledger;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

// Gives every HTTP request an id and writes one log line per request.
//
// The id is put into the MDC (a per-thread map that the logger reads), so every log line
// written while handling this request carries the same requestId. When a client reports
// a problem, the X-Request-Id from their response finds all the log lines of that request.
//
// If the caller already sent an X-Request-Id (for example a gateway in front of us), we keep it,
// so the same id can be followed across services. Otherwise we create a new one.
//
// HIGHEST_PRECEDENCE: this filter runs first, before Spring Security. So a request that
// security rejects (401) still gets an id and a log line.
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Request-Id";

    // The id ends up in our logs, so we only accept short, harmless values.
    // Anything else (too long, spaces, line breaks...) is replaced by a fresh id.
    private static final Pattern VALID_REQUEST_ID = Pattern.compile("[A-Za-z0-9-]{1,64}");

    private static final Logger log = LoggerFactory.getLogger(RequestIdFilter.class);

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = request.getHeader(HEADER);
        if (requestId == null || !VALID_REQUEST_ID.matcher(requestId).matches()) {
            requestId = UUID.randomUUID().toString();
        }

        MDC.put("requestId", requestId);
        response.setHeader(HEADER, requestId);
        long startNanos = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            long durationMillis = (System.nanoTime() - startNanos) / 1_000_000;
            log.info("{} {} -> {} in {} ms",
                    request.getMethod(), request.getRequestURI(), response.getStatus(), durationMillis);
            // The thread goes back to the server's pool and will serve another request next,
            // so the id must not stay behind.
            MDC.remove("requestId");
        }
    }
}
