package com.climatewallah.platform.web;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import org.bson.Document;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Server side price of a client service. Checkout charges it, and a submission that needs a payment reports it. */
public final class ServiceFee {
    private ServiceFee() {}

    public record Tier(String id, String label, long max_sqft, long base_paise, Long expert_paise) {}
    public record Quote(boolean energy, boolean expert, boolean paid_mode, Boolean complimentary_submission,
                 Boolean complimentary_expert, String payment_status, String paid_service,
                 String target_area, String target_unit, String built_up_area, String built_up_unit,
                 List<Tier> area_tiers, String certification_type, BigDecimal price_multiplier,
                 BigDecimal gst_rate, Long energy_standard_paise, Long energy_expert_paise) {
        public Quote {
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

    public static void price(Map<String,Object> out, long base, BigDecimal rate) {
        rate = Objects.requireNonNullElse(rate,BigDecimal.valueOf(18));
        if (base<0 || rate.signum()<0) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT);
        long tax = round(BigDecimal.valueOf(base).multiply(rate).movePointLeft(2));
        out.put("currency","INR");
        out.put("subtotal_paise",base);
        out.put("gst_rate",rate);
        out.put("gst_paise",tax);
        out.put("total_paise",Math.addExact(base,tax));
    }

    public static Map<String,Object> service(Quote q) {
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

    private static Document part(Document d, String key) { return d.get(key) instanceof Document found ? found : new Document(); }
    private static Long whole(Document d, String key) { return d.get(key) instanceof Number n ? n.longValue() : null; }
    private static BigDecimal decimal(Document d, String key) { return d.get(key) instanceof Number n ? new BigDecimal(n.toString()) : null; }
    private static String text(Document d, String key) { return Objects.toString(d.get(key),null); }

    /** The price of one project or audit under the stored settings. The certification type is null for an energy audit. */
    public static Document quote(Document settings, Document type, Document project, boolean energy, boolean expert) {
        var info = part(project,"building_info");
        var payment = part(project,"review_payment");
        var tiers = new ArrayList<Tier>();
        if (settings.get("area_tiers") instanceof List<?> rows) for (Object row : rows) if (row instanceof Document t)
            tiers.add(new Tier(text(t,"id"),text(t,"label"),Objects.requireNonNullElse(whole(t,"max_sqft"),0L),
                    Objects.requireNonNullElse(whole(t,"base_paise"),0L),whole(t,"expert_paise")));
        var out = new Document(service(new Quote(energy,expert,Boolean.TRUE.equals(settings.get("paid_mode")),
                Boolean.TRUE.equals(project.get("complimentary_submission")),
                Boolean.TRUE.equals(part(project,"expert_request").get("complimentary")),text(payment,"status"),
                text(part(payment,"quote"),"service"),text(info,"target_area"),text(info,"target_unit"),
                text(info,"built_up_area"),text(info,"built_up_unit"),tiers,text(project,"certification_type"),
                type==null ? null : decimal(type,"price_multiplier"),decimal(settings,"gst_rate"),
                whole(settings,"energy_standard_paise"),whole(settings,"energy_expert_paise"))));
        if (out.get("gst_rate") instanceof BigDecimal rate) out.put("gst_rate",rate.doubleValue());
        return out;
    }

    /** Stops a request that must be paid first. The owner receives the price, because the browser opens the checkout from it. */
    public static void require(Document quote, boolean owner) {
        boolean open = Boolean.TRUE.equals(quote.get("custom_quote"));
        if (!open && quote.get("total_paise") instanceof Number total && total.longValue()==0) return;
        throw new PaymentRequired(owner ? quote : "The project owner must complete payment first.");
    }
}
