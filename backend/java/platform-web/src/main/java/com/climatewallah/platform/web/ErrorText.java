package com.climatewallah.platform.web;

import java.io.IOException;
import java.util.Map;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.HandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** User-visible text for a rejection that has no specific reason. Existing forms show it as is. */
final class ErrorText {
    private static final JsonNode EXISTING = load();
    private static final Map<Integer, String> GENERAL = Map.of(
            400, "Check the entered information and try again.",
            404, "Not found",
            409, "This record changed or is not ready for this action. Refresh and try again.",
            422, "Check the entered information and try again.",
            429, "Too many requests. Wait a moment and try again.");

    private static JsonNode load() {
        try (var input = ErrorText.class.getResourceAsStream("/legacy-messages.json")) {
            return new JsonMapper().readTree(input);
        } catch (IOException failure) {
            throw new IllegalStateException("Missing error text", failure);
        }
    }

    static String of(int status, WebRequest request, String fallback) {
        if (!(request instanceof ServletWebRequest web)) return GENERAL.getOrDefault(status, fallback);
        if (status == 401) {
            var cookies = web.getRequest().getCookies();
            if (cookies != null) for (var cookie : cookies)
                if ("access_token".equals(cookie.getName())) return "Session expired";
            return "Not authenticated";
        }
        // The matched template identifies the operation. Unknown operations use the general text.
        if (request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST) instanceof String route) {
            var text = EXISTING.path(web.getHttpMethod().name() + " " + route).path(Integer.toString(status));
            if (text.isString()) return text.asString();
        }
        return GENERAL.getOrDefault(status, fallback);
    }
}
