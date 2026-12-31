package com.climatewallah.platform.web;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerMapping;
import static org.junit.jupiter.api.Assertions.*;

/** The existing frontend reads detail and request_id from every rejection. */
class ErrorTextTest {
    private static ServletWebRequest request(String verb, String route) {
        var request = new MockHttpServletRequest(verb, "/any");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, route);
        return new ServletWebRequest(request);
    }

    @Test void existingOperationsKeepTheirText() {
        assertEquals("Account unavailable.", ErrorText.of(404, request("GET", "/api/access/admins/{key}/history"), "x"));
        assertEquals("Not found", ErrorText.of(404, request("GET", "/api/other"), "x"));
        assertEquals("Forbidden", ErrorText.of(403, request("GET", "/api/other"), "Forbidden"));
    }

    @Test void expiredAndMissingSessionsDiffer() {
        var web = request("GET", "/api/auth/me");
        assertEquals("Not authenticated", ErrorText.of(401, web, "x"));
        ((MockHttpServletRequest) web.getRequest()).setCookies(new Cookie("access_token", "old"));
        assertEquals("Session expired", ErrorText.of(401, web, "x"));
    }

    @Test void explicitReasonsReachTheUserAndServerFailuresDoNot() throws Exception {
        var errors = new ApiErrors();
        var shown = (ApiErrors.Problem) errors.handleException(
                new ResponseStatusException(HttpStatus.CONFLICT, "Already attached."), request("POST", "/api/x")).getBody();
        assertEquals("Already attached.", shown.detail());
        var hidden = (ApiErrors.Problem) errors.handleException(
                new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "mongo at 10.0.0.1"), request("POST", "/api/x")).getBody();
        assertEquals("Service unavailable. Please retry shortly.", hidden.detail());
        assertEquals(422, errors.upload(new MultipartException("not multipart"), request("POST", "/api/x")).getStatusCode().value());
    }
}
