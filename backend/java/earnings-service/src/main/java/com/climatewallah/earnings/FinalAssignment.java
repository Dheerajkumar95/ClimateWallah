package com.climatewallah.earnings;

import java.math.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("rehearsal")
final class FinalAssignment {
    record Snapshot(String project_id, String status, Boolean energy, String assigned, String professional_id,
                    String role, long assignment_version, long claim_version, String forwarded_by,
                    String latest_review_id, String issued_review_id, String issued_by,
                    boolean paid_mode, Boolean complimentary, Boolean project_demo, Boolean professional_demo,
                    Long base_paise, Boolean gst_registered, BigDecimal gst_rate) {
        Snapshot {
            energy=Boolean.TRUE.equals(energy);
            complimentary=Boolean.TRUE.equals(complimentary);
            project_demo=Boolean.TRUE.equals(project_demo);
            professional_demo=Boolean.TRUE.equals(professional_demo);
            gst_registered=Boolean.TRUE.equals(gst_registered);
        }
    }

    @PostMapping("/internal/earnings/eligibility")
    Map<String,Object> evaluate(@RequestBody Snapshot s) {
        long base = Objects.requireNonNullElse(s.base_paise(),s.energy()?0L:29900L);
        String id = s.professional_id();
        boolean eligible = s.paid_mode() && !s.complimentary() && !s.project_demo() && !s.professional_demo()
                && base>0 && id!=null && !id.isBlank() && id.equals(s.assigned())
                && s.project_id()!=null && !s.project_id().isBlank()
                && s.assignment_version()>=0 && s.assignment_version()==s.claim_version();
        if (s.energy()) {
            eligible &= "auditor".equals(s.role()) && "completed".equals(s.status())
                    && s.latest_review_id()!=null && !s.latest_review_id().isBlank()
                    && s.latest_review_id().equals(s.issued_review_id()) && Objects.equals(id,s.issued_by());
        } else {
            eligible &= "reviewer".equals(s.role()) && ("certified".equals(s.status()) || "rejected".equals(s.status()))
                    && (s.forwarded_by()==null || Objects.equals(id,s.forwarded_by()));
        }
        if (!eligible) return Map.of("eligible",false);
        BigDecimal rate = s.gst_registered() ? Objects.requireNonNullElse(s.gst_rate(),BigDecimal.valueOf(18)) : BigDecimal.ZERO;
        if (rate.signum()<0 || Math.abs((long)rate.scale())>100) return Map.of("eligible",false);
        long tax = BigDecimal.valueOf(base).multiply(rate).movePointLeft(2).setScale(0,RoundingMode.HALF_UP).longValueExact();
        return Map.of("eligible",true,"key",(s.energy()?"energy-":"cert-")+s.project_id(),
                "kind",s.energy()?"energy_audit":"project_review","reviewer_id",id,
                "base_paise",base,"gst_rate",rate,"gst_paise",tax,"gross_paise",Math.addExact(base,tax));
    }
}
