package com.epam.gym_workload.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class WorkloadTransactionFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Transaction-Id";
    private static final String MDC_KEY = "transactionId";
    private static final String LOG_ID = "logTransactionId";
    private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Logger log = LoggerFactory.getLogger(WorkloadTransactionFilter.class);

    private static boolean isUuid(String id) {
        try {
            return UUID.fromString(id).toString().equalsIgnoreCase(id);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    static String currentId() {
        return MDC.get(MDC_KEY);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String candidate = request.getHeader(HEADER);
        String id = candidate != null && VALID_ID.matcher(candidate).matches()
                ? candidate : UUID.randomUUID().toString();
        MDC.put(MDC_KEY, id);
        MDC.put(LOG_ID, id.equals(candidate) && !isUuid(candidate) ? UUID.randomUUID().toString() : id);
        response.setHeader(HEADER, id);
        long start = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            long millis = (System.nanoTime() - start) / 1_000_000;
            if (response.getStatus() >= 400) {
                log.warn("HTTP method={} route={} status={} elapsedMs={}",
                        request.getMethod(), pattern, response.getStatus(), millis);
            } else {
                log.info("HTTP method={} route={} status={} elapsedMs={}",
                        request.getMethod(), pattern, response.getStatus(), millis);
            }
            MDC.remove(MDC_KEY);
            MDC.remove(LOG_ID);
        }
    }
}
