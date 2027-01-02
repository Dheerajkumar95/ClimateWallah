package com.climatewallah.certification;

import java.time.Instant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
final class HealthController {
    record Health(String status, Instant time) {}

    // Preserve the legacy response on this isolated port during migration.
    @GetMapping("/api/health")
    Health health() {
        return new Health("ok", Instant.now());
    }
}
