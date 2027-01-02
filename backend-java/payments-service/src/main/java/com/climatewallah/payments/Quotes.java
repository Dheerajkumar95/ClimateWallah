package com.climatewallah.payments;

import java.math.*;
import java.util.*;
import com.climatewallah.platform.web.ServiceFee;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("rehearsal")
@RequestMapping("/internal/pricing")
final class Quotes {
    @PostMapping("/service")
    Map<String,Object> service(@RequestBody ServiceFee.Quote q) { return ServiceFee.service(q); }

    record Plan(String role, Long reviewer_monthly_plan_paise, Long auditor_monthly_plan_paise,
                Integer reviewer_plan_days, Integer auditor_plan_days, Integer reviewer_monthly_limit,
                Integer auditor_monthly_limit, BigDecimal gst_rate) {
        Plan {
            reviewer_monthly_limit=Objects.requireNonNullElse(reviewer_monthly_limit,0);
            auditor_monthly_limit=Objects.requireNonNullElse(auditor_monthly_limit,0);
        }
    }

    @PostMapping("/professional")
    Map<String,Object> professional(@RequestBody Plan p) {
        boolean auditor = "auditor".equals(p.role());
        if (!auditor && !"reviewer".equals(p.role())) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
        long base = Objects.requireNonNullElse(p.reviewer_monthly_plan_paise(),29900L);
        int days = Objects.requireNonNullElse(p.reviewer_plan_days(),30);
        if (auditor) {
            base = Objects.requireNonNullElse(p.auditor_monthly_plan_paise(),base);
            days = Objects.requireNonNullElse(p.auditor_plan_days(),days);
        }
        Map<String,Object> out = new LinkedHashMap<>();
        ServiceFee.price(out,base,p.gst_rate());
        out.put("role",p.role());
        out.put("plan_days",days);
        out.put("limit",auditor?p.auditor_monthly_limit():p.reviewer_monthly_limit());
        out.put("label",(auditor?"Auditor":"Reviewer")+" plan - "+days+" days");
        return out;
    }
}
