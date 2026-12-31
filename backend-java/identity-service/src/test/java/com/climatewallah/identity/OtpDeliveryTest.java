package com.climatewallah.identity;

import com.climatewallah.platform.web.Mailer;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

class OtpDeliveryTest {
    @Test void onlyListedPeopleReceiveCodes() {
        assertTrue(Mailer.listed("one@example.org","One@example.org"));
        assertTrue(Mailer.listed("one@example.org, two@example.org","two@example.org"));
        assertFalse(Mailer.listed("one@example.org,two@example.org","three@example.org"));
        assertFalse(Mailer.listed("one@example.org","one@example.org,three@example.org"));
        assertFalse(Mailer.listed("",""));
        assertFalse(Mailer.listed(",","one@example.org"));
    }

    @Test void nothingIsSentWithoutTheSetting() {
        var error=assertThrows(ResponseStatusException.class,
                () -> new SmtpOtpDelivery(new MockEnvironment()).send("one@example.org","123456","reset"));
        assertEquals(503,error.getStatusCode().value());
    }
}
