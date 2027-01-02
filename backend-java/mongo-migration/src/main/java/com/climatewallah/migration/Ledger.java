package com.climatewallah.migration;

import com.mongodb.client.MongoDatabase;
import java.math.*;
import java.util.*;
import java.util.function.Predicate;
import org.bson.Document;

/**
 * Read-only check that receipts, plans, earnings and payouts agree with each other before a copy. Counts only.
 * MONEY lines must be explained one by one. OPEN lines must be finished in the existing application first.
 * NOTE lines are expected differences in older records.
 */
final class Ledger {
    private static final Set<String> FAILED = Set.of("failed", "cancelled", "rejected", "reversed");
    private final List<Reconcile.Finding> findings;
    private final List<Document> orders, earnings, payouts;
    private final Map<String, Document> projects = new HashMap<>(), users;

    private Ledger(MongoDatabase db, List<Reconcile.Finding> findings) {
        this.findings = findings;
        orders = rows(db, "payment_orders", "");
        earnings = rows(db, "reviewer_earnings", "");
        payouts = rows(db, "payouts", "");
        users = index(rows(db, "users", "id role subscription applied_plan_orders is_demo"));
        for (var row : rows(db, "certification_projects", "id client_id reviewer_id status forwarded_by assignment_version review_payment is_demo"))
            projects.put("project_review:" + row.get("id"), row);
        for (var row : rows(db, "energy_audits", "id client_id auditor_id status assignment_version review_payment is_demo"))
            projects.put("energy_audit:" + row.get("id"), row);
    }

    static void check(MongoDatabase db, Set<String> names, List<Reconcile.Finding> findings) {
        if (Collections.disjoint(names, Set.of("payment_orders", "reviewer_earnings", "payouts"))) return;
        var work = new Ledger(db, findings);
        work.receipts();
        work.plans();
        work.earnings();
        work.payouts();
    }

    private static List<Document> rows(MongoDatabase db, String name, String fields) {
        var shown = new Document();
        for (String field : fields.split(" ")) if (!field.isEmpty()) shown.append(field, 1);
        return db.getCollection(name).find().projection(shown).into(new ArrayList<>());
    }

    private static Map<String, Document> index(List<Document> rows) {
        var out = new HashMap<String, Document>();
        for (var row : rows) out.put(String.valueOf(row.get("id")), row);
        return out;
    }

    private void count(String check, String subject, List<Document> rows, Predicate<Document> problem) {
        findings.add(new Reconcile.Finding(check, subject, rows.size(), rows.stream().filter(problem).count()));
    }

    private void unique(String subject, List<Document> rows, String field) {
        var seen = new HashSet<Object>();
        count("MONEY", subject + " used twice", rows.stream().filter(r -> text(r, field)).toList(), r -> !seen.add(r.get(field)));
    }

    private static boolean text(Document row, String field) { return row.get(field) instanceof String s && !s.isBlank(); }
    private static Document part(Document row, String field) { return row != null && row.get(field) instanceof Document d ? d : new Document(); }
    private static long paise(Document row, String... fields) {
        for (String field : fields) if (row.get(field) instanceof Number n) return n.longValue();
        return 0;
    }
    private static Predicate<Document> state(String... names) { return r -> List.of(names).contains(r.get("status")); }

    private void receipts() {
        var paid = orders.stream().filter(state("paid")).toList();
        count("OPEN", "checkouts without a result", orders, state("creating", "created", "failed", "applying", "verification_pending"));
        count("OPEN", "payments that did not take effect", orders, state("apply_failed", "needs_reconciliation"));
        count("MONEY", "paid without a payment reference", paid, r -> !text(r, "transaction_id") && !text(r, "payment_id"));
        count("MONEY", "paid amount differs from the quote", paid, r -> part(r, "quote").get("total_paise") instanceof Number n && n.longValue() != paise(r, "amount_paise"));
        count("MONEY", "paid without an amount", paid, r -> paise(r, "amount_paise") <= 0);
        count("MONEY", "refund total differs from the refunds", paid, r -> paise(r, "refunded_paise") != r.getList("refunds", Document.class, List.of())
                .stream().mapToLong(x -> paise(x, "amount_paise")).sum());
        count("MONEY", "refunded more than paid", paid, r -> paise(r, "refunded_paise") > paise(r, "amount_paise"));
        for (String field : List.of("transaction_id", "invoice_number")) unique("payment_orders." + field, orders, field);
        var fees = paid.stream().filter(r -> "client_review_fee".equals(r.get("kind"))).toList();
        count("MONEY", "paid fee missing on its project", fees, r -> {
            var fee = part(projects.get(("energy".equals(part(r, "quote").get("product")) ? "energy_audit:" : "project_review:") + r.get("project_id")), "review_payment");
            return !"paid".equals(fee.get("status")) || !same(fee, r);
        });
        var covered = projects.values().stream().filter(p -> "paid".equals(part(p, "review_payment").get("status"))).toList();
        count("MONEY", "project marked paid without a paid order", covered, p -> paid.stream()
                .noneMatch(r -> Objects.equals(p.get("id"), r.get("project_id")) && Objects.equals(p.get("client_id"), r.get("owner_id"))));
        count("NOTE", "receipt without a stored number", paid, r -> !text(r, "invoice_number"));
        count("NOTE", "receipt of another payment method", paid, r -> !"razorpay".equals(r.get("provider")));
        count("NOTE", "order with the older reference field only", orders, r -> !text(r, "provider_order_id") && text(r, "razorpay_order_id"));
    }

    private static boolean same(Document fee, Document order) {
        for (String field : List.of("transaction_id", "payment_id"))
            if (text(fee, field) && (fee.get(field).equals(order.get("transaction_id")) || fee.get(field).equals(order.get("payment_id")))) return true;
        return false;
    }

    private void plans() {
        var plans = orders.stream().filter(state("paid")).filter(r -> String.valueOf(r.get("kind")).endsWith("_monthly_plan")).toList();
        count("MONEY", "paid plan missing on its account", plans, r -> {
            var user = users.get(String.valueOf(r.get("owner_id")));
            if (user == null) return true;
            var applied = user.getList("applied_plan_orders", Object.class, List.of());
            // Accounts from before the list existed only name their latest order.
            return applied.isEmpty() ? user.get("subscription") == null : !applied.contains(r.get("id"));
        });
        var known = new HashSet<Object>();
        for (var r : plans) known.addAll(Arrays.asList(r.get("provider_order_id"), r.get("razorpay_order_id")));
        known.remove(null);
        var subscribed = users.values().stream().filter(u -> !Boolean.TRUE.equals(u.get("is_demo")) && text(part(u, "subscription"), "order_id")).toList();
        count("MONEY", "plan without a paid order", subscribed, u -> !known.contains(part(u, "subscription").get("order_id")));
    }

    private void earnings() {
        count("MONEY", "earning total differs from its parts", earnings, r -> r.get("gross_paise") instanceof Number
                && paise(r, "gross_paise") != paise(r, "base_paise") + paise(r, "gst_paise"));
        count("MONEY", "earning tax differs from its rate", earnings, r -> r.get("gst_rate") instanceof Number rate && new BigDecimal(rate.toString())
                .multiply(BigDecimal.valueOf(paise(r, "base_paise"))).movePointLeft(2).setScale(0, RoundingMode.HALF_UP).longValue() != paise(r, "gst_paise"));
        var seen = new HashSet<String>();
        count("MONEY", "second earning for one project", earnings, r -> !seen.add(r.get("kind") + ":" + r.get("project_id")));
        var claims = earnings.stream().filter(state("pending", "approved", "processing")).toList();
        count("MONEY", "open earning without a final project of this professional", claims, r -> {
            var p = projects.get(r.get("kind") + ":" + r.get("project_id"));
            boolean energy = "energy_audit".equals(r.get("kind"));
            return p == null || !Objects.equals(r.get("reviewer_id"), p.get(energy ? "auditor_id" : "reviewer_id"))
                    || !(energy ? Set.of("completed") : Set.of("certified", "rejected")).contains(String.valueOf(p.get("status")))
                    || !energy && !Objects.equals(p.getOrDefault("forwarded_by", r.get("reviewer_id")), r.get("reviewer_id"))
                    || r.containsKey("assignment_version") && paise(r, "assignment_version") != paise(p, "assignment_version");
        });
    }

    private void payouts() {
        var batches = index(payouts);
        var members = new HashMap<String, List<Document>>();
        for (var r : earnings) if (text(r, "payout_id")) members.computeIfAbsent(r.getString("payout_id"), k -> new ArrayList<>()).add(r);
        count("OPEN", "payouts without a result", payouts, r -> !"processed".equals(r.get("status")) && !FAILED.contains(String.valueOf(r.get("status"))));
        var done = payouts.stream().filter(r -> !FAILED.contains(String.valueOf(r.get("status")))).toList();
        count("MONEY", "payout amount differs from its earnings", done, r -> members.getOrDefault(String.valueOf(r.get("id")), List.of())
                .stream().mapToLong(e -> paise(e, "gross_paise", "base_paise")).sum() != paise(r, "amount_paise"));
        count("MONEY", "processed payout with an unpaid earning", payouts.stream().filter(state("processed")).toList(),
                r -> members.getOrDefault(String.valueOf(r.get("id")), List.of()).stream().anyMatch(state("paid").negate()));
        count("MONEY", "reserved or paid earning without its payout", earnings.stream().filter(state("processing", "paid")).toList(), r -> {
            var batch = batches.get(String.valueOf(r.get("payout_id")));
            return batch == null || FAILED.contains(String.valueOf(batch.get("status"))) || !Objects.equals(batch.get("reviewer_id"), r.get("reviewer_id"));
        });
        for (String field : List.of("manual_reference", "razorpay_payout_id")) unique("payouts." + field, payouts, field);
    }
}
