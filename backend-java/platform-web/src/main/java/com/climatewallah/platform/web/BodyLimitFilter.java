package com.climatewallah.platform.web;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stops a request body before it fills the memory of a small server. Routes that need no session get a much smaller limit.
 * File uploads keep the multipart limits of their service.
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
final class BodyLimitFilter extends OncePerRequestFilter {
    private static final List<String> OPEN = List.of("/api/public/","/api/auth/","/api/tools/");
    private static final JsonMapper JSON = new JsonMapper();
    private final long open, signedIn;

    BodyLimitFilter(@Value("${cw.limits.open-body:262144}") long open, @Value("${cw.limits.body:4194304}") long signedIn) {
        if (open < 1 || signedIn < open) throw new IllegalArgumentException("Invalid body limits");
        this.open = open;
        this.signedIn = signedIn;
    }

    private static ResponseStatusException tooLarge() {
        return new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "The request is too large.");
    }

    private static void refuse(HttpServletResponse response, HttpStatus status, String detail) throws IOException {
        response.setStatus(status.value());
        response.setContentType("application/json");
        String code = status == HttpStatus.BAD_REQUEST ? "BAD_INPUT" : status.name();
        JSON.writeValue(response.getOutputStream(), ApiErrors.Problem.of(code, status.getReasonPhrase(), java.util.Map.of(), detail));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // No name or search word holds this character, and the database cannot read it in a pattern.
        if (request.getQueryString() != null && request.getQueryString().contains("%00")) {
            refuse(response, HttpStatus.BAD_REQUEST, HttpStatus.BAD_REQUEST.getReasonPhrase());
            return;
        }
        String type = request.getContentType();
        if (type != null && type.strip().toLowerCase(java.util.Locale.ROOT).startsWith("multipart/")) {
            chain.doFilter(request, response);
            return;
        }
        long limit = OPEN.stream().anyMatch(request.getRequestURI()::startsWith) ? open : signedIn;
        if (request.getContentLengthLong() > limit) {
            response.setHeader("Connection","close");
            refuse(response, HttpStatus.CONTENT_TOO_LARGE, tooLarge().getReason());
            return;
        }
        chain.doFilter(request.getContentLengthLong() >= 0 ? request : new HttpServletRequestWrapper(request) {
            private ServletInputStream body;
            @Override public ServletInputStream getInputStream() throws IOException {
                if (body == null) body = new Counted(super.getInputStream(), limit);
                return body;
            }
            @Override public BufferedReader getReader() throws IOException {
                String encoding = getCharacterEncoding();
                return new BufferedReader(new InputStreamReader(getInputStream(), encoding == null ? "UTF-8" : encoding));
            }
        }, response);
    }

    /** A body without a declared length is counted while it is read. */
    private static final class Counted extends ServletInputStream {
        private final ServletInputStream in;
        private long left;
        Counted(ServletInputStream in, long limit) { this.in = in; left = limit; }

        private int count(int n) {
            if (n > 0 && (left -= n) < 0) throw tooLarge();
            return n;
        }
        @Override public int read() throws IOException {
            int value = in.read();
            if (value >= 0) count(1);
            return value;
        }
        @Override public int read(byte[] target, int from, int length) throws IOException { return count(in.read(target, from, length)); }
        @Override public boolean isFinished() { return in.isFinished(); }
        @Override public boolean isReady() { return in.isReady(); }
        @Override public void setReadListener(ReadListener listener) { in.setReadListener(listener); }
        @Override public void close() throws IOException { in.close(); }
    }
}
