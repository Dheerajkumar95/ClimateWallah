package com.climatewallah.platform.web;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
final class ApiErrors extends ResponseEntityExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);
    private static final boolean MONGO = org.springframework.util.ClassUtils.isPresent(
            "com.mongodb.MongoTimeoutException", ApiErrors.class.getClassLoader());

    /** Existing clients read detail and request_id. The remaining fields are the Java error envelope. */
    record Problem(String code, String message, String traceId, Map<String, String> fields,
                   Object detail, @JsonProperty("request_id") String requestId) {
        static Problem of(String code, String message, Map<String, String> fields, Object detail) {
            String id = MDC.get("requestId");
            return new Problem(code, message, id, fields, detail, id);
        }
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object ignored,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> fields = new TreeMap<>();
        // The JSON reader hides the refusal of a body that turned out to be too large while it was read.
        if (ex instanceof HttpMessageNotReadableException) for (Throwable cause = ex.getCause(); cause != null; cause = cause.getCause())
            if (cause instanceof ResponseStatusException refusal) return handleExceptionInternal(refusal, null, headers, refusal.getStatusCode(), request);
        if (ex instanceof MethodArgumentNotValidException validation) {
            status = HttpStatus.UNPROCESSABLE_CONTENT;
            validation.getBindingResult().getFieldErrors()
                    .forEach(error -> fields.put(error.getField(), "Invalid value"));
        } else if (ex instanceof HttpMessageNotReadableException || ex instanceof TypeMismatchException
                || ex instanceof ServletRequestBindingException || ex instanceof MissingServletRequestPartException
                || ex instanceof HttpMediaTypeNotSupportedException) {
            // The existing API reports every malformed parameter or body as a validation failure.
            status = HttpStatus.UNPROCESSABLE_CONTENT;
        }
        HttpStatus known = HttpStatus.resolve(status.value());
        String code = switch (status.value()) {
            case 400 -> "BAD_INPUT";
            case 422 -> "RULE_FAILED";
            default -> known == null ? "REQUEST_FAILED" : known.name();
        };
        String message = known == null ? "Request failed" : known.getReasonPhrase();
        Object detail = message;
        if (status.is5xxServerError()) detail = "Service unavailable. Please retry shortly.";
        else if (!fields.isEmpty()) detail = fields.keySet().stream().limit(10)
                .map(name -> Map.of("loc", List.of("body", name), "msg", "Invalid value", "type", "value_error")).toList();
        else if (ex instanceof PaymentRequired unpaid) detail = unpaid.detail();
        else if (ex instanceof ResponseStatusException failure && failure.getReason() != null) detail = failure.getReason();
        else detail = ErrorText.of(status.value(), request, message);
        return new ResponseEntity<>(Problem.of(code, message, fields, detail), headers, status);
    }

    /** A plain body on an upload route is a client error, not a server failure. */
    @ExceptionHandler(MultipartException.class)
    ResponseEntity<Object> upload(MultipartException error, WebRequest request) {
        var status = error instanceof MaxUploadSizeExceededException ? HttpStatus.CONTENT_TOO_LARGE : HttpStatus.UNPROCESSABLE_CONTENT;
        return handleExceptionInternal(error, null, new HttpHeaders(), status, request);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Problem> unexpected(Exception error) {
        Throwable cause = error;
        for (int depth = 0; cause.getCause() != null && depth < 20; depth++) cause = cause.getCause();
        if (MONGO && Mongo.unavailable(error)) {
            LOG.warn("Database unavailable, type={}", error.getClass().getName());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Problem.of(
                    "SERVICE_UNAVAILABLE", "Service Unavailable", Map.of(), "Service unavailable. Please retry shortly."));
        }
        // Types and places only. The text of an error can repeat personal data or a credential.
        var place = java.util.Arrays.stream(cause.getStackTrace()).filter(at -> at.getClassName().startsWith("com.climatewallah."))
                .findFirst().map(StackTraceElement::toString).orElse("unknown");
        LOG.error("Unhandled request failure, type={}, cause={}, at={}", error.getClass().getName(), cause.getClass().getName(), place);
        return ResponseEntity.internalServerError().body(Problem.of(
                "INTERNAL_ERROR", "Unable to complete request", Map.of(),
                "Service unavailable. Please retry shortly."));
    }
}
