package com.climatewallah.platform.web;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** A 402 answer whose detail is either a price or a sentence. */
public final class PaymentRequired extends ResponseStatusException {
    private final transient Object detail;

    PaymentRequired(Object detail) {
        super(HttpStatus.PAYMENT_REQUIRED);
        this.detail = detail;
    }

    Object detail() { return detail; }
}
