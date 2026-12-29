package com.climatewallah.platform.web;

import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
final class ApiErrors extends ResponseEntityExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

    record Problem(String code, String message, String traceId, Map<String, String> fields) {}

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object ignored,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> fields = new TreeMap<>();
        if (ex instanceof MethodArgumentNotValidException validation) {
            status = HttpStatus.UNPROCESSABLE_CONTENT;
            validation.getBindingResult().getFieldErrors()
                    .forEach(error -> fields.put(error.getField(), "Invalid value"));
        }
        HttpStatus known = HttpStatus.resolve(status.value());
        String code = switch (status.value()) {
            case 400 -> "BAD_INPUT";
            case 422 -> "RULE_FAILED";
            default -> known == null ? "REQUEST_FAILED" : known.name();
        };
        String message = known == null ? "Request failed" : known.getReasonPhrase();
        return new ResponseEntity<>(new Problem(code, message, MDC.get("requestId"), fields),
                headers, status);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Problem> unexpected(Exception error) {
        LOG.error("Unhandled request failure, type={}", error.getClass().getName());
        return ResponseEntity.internalServerError().body(new Problem(
                "INTERNAL_ERROR", "Unable to complete request", MDC.get("requestId"), Map.of()));
    }
}
