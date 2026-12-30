package com.climatewallah.payments;

import java.math.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("rehearsal")
@RequestMapping("/internal/pricing")
final class Quotes {
    record Tier(String id, String label, long max_sqft, long base_paise, Long expert_paise) {}
    record Quote(boolean energy, boolean expert, boolean paid_mode, Boolean complimentary_submission,
                 Boolean complimentary_expert, String payment_status, String paid_service,
                 String target_area, String target_unit, String built_up_area, String built_up_unit,
                 List<Tier> area_tiers, String certification_type, BigDecimal price_multiplier,
                 BigDecimal gst_rate, Long energy_standard_paise, Long energy_expert_paise) {
        Quote {
            complimentary_submission=Boolean.TRUE.equals(complimentary_submission);
            complimentary_expert=Boolean.TRUE.equals(complimentary_expert);
            energy_standard_paise=Objects.requireNonNullElse(energy_standard_paise,0L);
            energy_expert_paise=Objects.requireNonNullElse(energy_expert_paise,0L);
        }
    }

    private static long round(BigDecimal n) {
        if (n.signum()<0 || Math.abs((long)n.scale())>100)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
        try {
            return n.setScale(0,RoundingMode.HALF_UP).longValueExact();
        } catch (ArithmeticException invalid) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
        }
    }

    private static BigDecimal area(String raw) {
        try {
            var n = new BigDecimal(Objects.toString(raw,"0").strip());
            return n.max(BigDecimal.ZERO);
        } catch (NumberFormatException invalid) { return BigDecimal.ZERO; }
    }

    private static long sqft(Quote q) {
        BigDecimal value = area(q.target_area());
        String unit = q.target_unit();
        if (value.signum()==0) {
            value = area(q.built_up_area());
            unit = q.built_up_unit();
        }
        if (unit==null || unit.isEmpty() || Set.of("sq.m","sqm","m2","m²").contains(unit.toLowerCase(Locale.ROOT).replace(" ","")))
            value = value.multiply(new BigDecimal("10.7639104167"));
        return round(value);
    }

    private static void price(Map<String,Object> out, long base, BigDecimal rate) {
        rate = Objects.requireNonNullElse(rate,BigDecimal.valueOf(18));
        if (base<0 || rate.signum()<0) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
        long tax = round(BigDecimal.valueOf(base).multiply(rate).movePointLeft(2));
        out.put("currency","INR");
        out.put("subtotal_paise",base);
        out.put("gst_rate",rate);
        out.put("gst_paise",tax);
        out.put("total_paise",Math.addExact(base,tax));
    }

    @PostMapping("/service")
    Map<String,Object> service(@RequestBody Quote q) {
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("product",q.energy()?"energy":"certification");
        out.put("service",q.expert()?"expert":"standard");
        out.put("label",(q.energy()?"Energy audit":"Building certification")+(q.expert()?" - Expert assistance":" - Review"));
        boolean covered = "paid".equals(q.payment_status())
                ? !q.expert() || q.paid_service()==null || "expert".equals(q.paid_service())
                : !q.expert() && (q.complimentary_submission() || q.complimentary_expert());
        if (!q.paid_mode() || covered) {
            out.put("currency","INR");
            out.put("total_paise",0);
        } else if (q.energy()) {
            price(out,q.expert()?q.energy_expert_paise():q.energy_standard_paise(),q.gst_rate());
        } else {
            long area = sqft(q);
            out.put("area_sqft",area);
            Tier tier = q.area_tiers()==null ? null : q.area_tiers().stream().filter(t->area<=t.max_sqft()).findFirst().orElse(null);
            if (area==0 || tier==null) {
                out.put("custom_quote",true);
                out.put("message",area==0 ? "Enter a valid certification or built-up area before requesting a review quote."
                        : "This project exceeds the configured area tiers. Contact support for a quotation.");
                return out;
            }
            out.put("custom_quote",false);
            out.put("tier_id",tier.id());
            out.put("tier_label",tier.label());
            out.put("certification_type",Objects.requireNonNullElse(q.certification_type(),"IGBC"));
            long base = q.expert() && tier.expert_paise()!=null ? tier.expert_paise() : tier.base_paise();
            price(out,round(BigDecimal.valueOf(base).multiply(Objects.requireNonNullElse(q.price_multiplier(),BigDecimal.ONE))),q.gst_rate());
        }
        return out;
    }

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
        price(out,base,p.gst_rate());
        out.put("role",p.role());
        out.put("plan_days",days);
        out.put("limit",auditor?p.auditor_monthly_limit():p.reviewer_monthly_limit());
        out.put("label",(auditor?"Auditor":"Reviewer")+" plan - "+days+" days");
        return out;
    }
}
