package com.orderapi.filter;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.util.ContentCachingRequestWrapper;

import java.io.IOException;
import java.util.UUID;

/**
 * Servlet filter that:
 *  1. Assigns a unique X-Request-ID to every incoming request (generates one if absent).
 *  2. Wraps the request in a ContentCachingRequestWrapper so the raw body can be
 *     read multiple times (once by the filter chain, once by the controller).
 *  3. Adds the request ID to the MDC so every log line emitted during this request
 *     carries request_id automatically.
 */
@Component
@Order(1)
public class RequestIdFilter implements Filter {

    private static final Logger log = LoggerFactory.getLogger(RequestIdFilter.class);
    private static final String REQUEST_ID_HEADER = "X-Request-ID";
    private static final String MDC_KEY = "request_id";

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse,
                         FilterChain chain) throws IOException, ServletException {

        HttpServletRequest httpReq = (HttpServletRequest) servletRequest;
        HttpServletResponse httpResp = (HttpServletResponse) servletResponse;

        String requestId = httpReq.getHeader(REQUEST_ID_HEADER);
        if (requestId == null || requestId.isBlank()) {
            requestId = UUID.randomUUID().toString();
        }

        // Add to MDC so structured logs include the request ID on every line
        MDC.put(MDC_KEY, requestId);
        // Echo back to client
        httpResp.setHeader(REQUEST_ID_HEADER, requestId);

        // Wrap to allow multiple reads of the request body
        ContentCachingRequestWrapper wrappedReq = new ContentCachingRequestWrapper(httpReq);

        try {
            log.info("event=request_received method={} path={} request_id={}",
                    httpReq.getMethod(), httpReq.getRequestURI(), requestId);
            chain.doFilter(wrappedReq, httpResp);
            log.info("event=request_completed method={} path={} status={} request_id={}",
                    httpReq.getMethod(), httpReq.getRequestURI(), httpResp.getStatus(), requestId);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }
}
