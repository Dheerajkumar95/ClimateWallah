package com.climatewallah.catalog;

import com.climatewallah.platform.web.Quota;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** The tools of the website need no session and store every answer, so one address may only use them so often. */
@Component
@Profile("content-preview & rehearsal")
final class PublicQuota {
    private final Quota quota;
    PublicQuota(@Value("${cw.limits.public-writes:30}") int perMinute) { quota=new Quota(perMinute,Duration.ofMinutes(1)); }
    void take(HttpServletRequest request) { quota.take(request.getRemoteAddr()); }
}
