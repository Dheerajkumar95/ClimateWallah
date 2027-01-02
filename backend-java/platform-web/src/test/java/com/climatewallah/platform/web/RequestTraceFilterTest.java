package com.climatewallah.platform.web;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;

class RequestTraceFilterTest {
    @Test
    void validIdSurvives() {
        assertEquals("cw-test_1.2", RequestTraceFilter.normalize("cw-test_1.2"));
    }

    @Test
    void invalidIdsAreReplaced() {
        for (String invalid : new String[]{null, "", "id\r\nforged", "x".repeat(65)}) {
            UUID.fromString(RequestTraceFilter.normalize(invalid));
        }
    }

    @Test
    void restoresLoggingContextEvenAfterFailure() {
        var request = new MockHttpServletRequest();
        request.addHeader(RequestTraceFilter.HEADER, "inner");
        try (var ignored = MDC.putCloseable("requestId", "outer")) {
            assertThrows(IllegalStateException.class, () -> new RequestTraceFilter().doFilter(
                    request, new MockHttpServletResponse(), (req, res) -> {
                        assertEquals("inner", MDC.get("requestId"));
                        throw new IllegalStateException();
                    }));
            assertEquals("outer", MDC.get("requestId"));
        }
    }
}
