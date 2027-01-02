package com.climatewallah.migration;

import com.mongodb.client.*;
import java.util.*;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="CW_TEST_MONGO", matches="true")
class LedgerTest {
    /** Written by Python with an all-zero key. */
    static final String PYTHON = "gAAAAABrNuyAAAECAwQFBgcICQoLDA0OD0n0Bt9c1BlvioLQ_FYf2rVq_7BxVHB28VamTsP7wAXIM8bmS8cQm8Do0UjIaphl4rfy9UpQY1wUKmIUGUew1caOzyqW7SSa_T5uaIcpkcqyBCNedV-_tq9b63i5YEMERgL3bDBbIk-IItce4QxaUXPvj7bdL7aK1fzfPicAKn1rqskMzBvytP2IU-8sg91Iyw==";
    /** The same content in the format of the payments service, whose test opens this text too. */
    static final String JAVA = "AAECAwQFBgcICQoL.8+lSMWOS+pe2JzqKkWe7fgsCyffav7XW7ZiFZv1Zak3A157ELwReiVakkuTb0CxnRtat2on44bKA2X82YuPsz+QW0POxM3vBNrfM1ZM50lxd2cciyXagH0W3yARfquRkxGSZG/TVf71swWJn/dYoCIYVwjUnEVfgUjG4";
    static final String OLD = Base64.getUrlEncoder().encodeToString(new byte[32]), NEXT = Base64.getEncoder().encodeToString(new byte[32]);
    final String run = "l" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    final MongoClient client = MongoClients.create("mongodb://127.0.0.1:" + System.getenv().getOrDefault("CW_TEST_PORT", "27017"));
    final MongoDatabase db = client.getDatabase("fixture_" + run), stage = client.getDatabase(Migration.sealStage(run));

    @AfterEach void clear() {
        db.drop();
        stage.drop();
        client.close();
    }

    private void put(String name, String json) { db.getCollection(name).insertOne(Document.parse(json)); }
    private void set(String name, String id, String json) {
        assertEquals(1, db.getCollection(name).updateOne(new Document("id", id), new Document("$set", Document.parse(json))).getModifiedCount(), json);
    }
    private Map<String, Long> problems(String kind) {
        var out = new TreeMap<String, Long>();
        for (var row : Reconcile.run(db)) if (row.check().equals(kind) && row.problems() > 0) out.put(row.subject(), row.problems());
        return out;
    }

    /** Records as the existing application writes them. */
    private void books() {
        put("users", "{id:'client'}");
        put("users", "{id:'pro', subscription:{order_id:'order_2'}, applied_plan_orders:['plan']}");
        put("certification_projects", "{id:'p1', client_id:'client', reviewer_id:'pro', forwarded_by:'pro', status:'certified', assignment_version:1, review_payment:{status:'paid', payment_id:'pay_1'}}");
        put("energy_audits", "{id:'a1', client_id:'client', auditor_id:'pro', status:'completed'}");
        put("payment_orders", "{id:'fee', kind:'client_review_fee', owner_id:'client', project_id:'p1', status:'paid', provider:'razorpay', amount_paise:11800, quote:{total_paise:11800}, "
                + "provider_order_id:'order_1', transaction_id:'pay_1', invoice_number:'CW-1', refunded_paise:300, refunds:[{id:'r1', amount_paise:100},{id:'r2', amount_paise:200}]}");
        put("payment_orders", "{id:'plan', kind:'reviewer_monthly_plan', owner_id:'pro', status:'paid', provider:'razorpay', amount_paise:35282, quote:{total_paise:35282}, "
                + "provider_order_id:'order_2', transaction_id:'pay_2', invoice_number:'CW-2'}");
        put("reviewer_earnings", "{id:'e1', kind:'project_review', project_id:'p1', reviewer_id:'pro', assignment_version:1, status:'paid', payout_id:'b1', base_paise:29900, gst_rate:18, gst_paise:5382, gross_paise:35282}");
        put("reviewer_earnings", "{id:'e2', kind:'energy_audit', project_id:'a1', reviewer_id:'pro', assignment_version:0, status:'pending', base_paise:100, gst_rate:0, gst_paise:0, gross_paise:100}");
        put("payouts", "{id:'b1', reviewer_id:'pro', provider:'manual', status:'processed', amount_paise:35282, manual_reference:'UTR-1'}");
        put("payouts", "{id:'b0', reviewer_id:'pro', provider:'razorpayx', status:'failed', amount_paise:35282}");
    }

    @Test void consistentBooksHaveNoFindings() {
        books();
        assertEquals(Map.of(), problems("MONEY"));
        assertEquals(Map.of(), problems("OPEN"));
        assertEquals(Map.of(), problems("NOTE"));
    }

    @Test void everyDisagreementIsCounted() {
        books();
        var before = db.runCommand(new Document("dbHash", 1)).get("md5");
        problems("MONEY");
        assertEquals(before, db.runCommand(new Document("dbHash", 1)).get("md5"));
        record Case(String table, String id, String good, String bad, String kind, String finding) {}
        for (var c : List.of(
                new Case("payment_orders", "fee", "{status:'paid'}", "{status:'apply_failed'}", "OPEN", "payments that did not take effect"),
                new Case("payment_orders", "fee", "{status:'paid'}", "{status:'created'}", "OPEN", "checkouts without a result"),
                new Case("payment_orders", "fee", "{status:'paid'}", "{status:'cancelled'}", "MONEY", "project marked paid without a paid order"),
                new Case("payment_orders", "fee", "{'quote.total_paise':11800}", "{'quote.total_paise':1}", "MONEY", "paid amount differs from the quote"),
                new Case("payment_orders", "fee", "{refunded_paise:300}", "{refunded_paise:301}", "MONEY", "refund total differs from the refunds"),
                new Case("payment_orders", "fee", "{refunded_paise:300}", "{refunded_paise:99999}", "MONEY", "refunded more than paid"),
                new Case("payment_orders", "plan", "{transaction_id:'pay_2'}", "{transaction_id:'pay_1'}", "MONEY", "payment_orders.transaction_id used twice"),
                new Case("payment_orders", "plan", "{invoice_number:'CW-2'}", "{invoice_number:'CW-1'}", "MONEY", "payment_orders.invoice_number used twice"),
                new Case("payment_orders", "plan", "{invoice_number:'CW-2'}", "{invoice_number:null}", "NOTE", "receipt without a stored number"),
                new Case("payment_orders", "plan", "{provider:'razorpay'}", "{provider:'qr'}", "NOTE", "receipt of another payment method"),
                new Case("payment_orders", "plan", "{provider_order_id:'order_2'}", "{provider_order_id:'order_x'}", "MONEY", "plan without a paid order"),
                new Case("certification_projects", "p1", "{'review_payment.payment_id':'pay_1'}", "{'review_payment.payment_id':'pay_x'}", "MONEY", "paid fee missing on its project"),
                new Case("users", "pro", "{applied_plan_orders:['plan']}", "{applied_plan_orders:['other']}", "MONEY", "paid plan missing on its account"),
                new Case("reviewer_earnings", "e1", "{gross_paise:35282}", "{gross_paise:1}", "MONEY", "earning total differs from its parts"),
                new Case("reviewer_earnings", "e1", "{gst_paise:5382}", "{gst_paise:1}", "MONEY", "earning tax differs from its rate"),
                new Case("reviewer_earnings", "e1", "{status:'paid'}", "{status:'processing'}", "MONEY", "processed payout with an unpaid earning"),
                new Case("reviewer_earnings", "e1", "{payout_id:'b1'}", "{payout_id:'b0'}", "MONEY", "reserved or paid earning without its payout"),
                new Case("reviewer_earnings", "e2", "{reviewer_id:'pro'}", "{reviewer_id:'client'}", "MONEY", "open earning without a final project of this professional"),
                new Case("reviewer_earnings", "e2", "{assignment_version:0}", "{assignment_version:2}", "MONEY", "open earning without a final project of this professional"),
                new Case("reviewer_earnings", "e2", "{kind:'energy_audit',project_id:'a1'}", "{kind:'project_review',project_id:'p1'}", "MONEY", "second earning for one project"),
                new Case("energy_audits", "a1", "{status:'completed'}", "{status:'draft'}", "MONEY", "open earning without a final project of this professional"),
                new Case("payouts", "b1", "{status:'processed'}", "{status:'awaiting_manual_transfer'}", "OPEN", "payouts without a result"),
                new Case("payouts", "b1", "{amount_paise:35282}", "{amount_paise:1}", "MONEY", "payout amount differs from its earnings"))) {
            set(c.table, c.id, c.bad);
            assertEquals(1L, problems(c.kind).get(c.finding), c.toString());
            set(c.table, c.id, c.good);
        }
        put("payment_orders", "{id:'late', status:'paid', kind:'other', provider:'razorpay', provider_order_id:'order_9'}");
        assertEquals(Set.of("paid without a payment reference", "paid without an amount"), problems("MONEY").keySet());
    }

    @Test void payoutDetailsAreConvertedWithoutBeingShown() throws Exception {
        var work = new Sealed(OLD, NEXT);
        db.getCollection("users").insertMany(List.of(
                new Document("id", "u1").append("payout_profile", new Document("encrypted", PYTHON)),
                new Document("id", "u2").append("payout_profile", new Document("encrypted", PYTHON.substring(0, 60) + "A" + PYTHON.substring(61))),
                new Document("id", "u3").append("payout_profile", new Document("bank_last4", "1234")), new Document("id", "u4")));
        assertEquals("SEALED_PROFILE users.payout_profile total=2 problems=1", work.profiles(db, null).toString());
        assertNull(stage.listCollectionNames().first());
        work.profiles(db, stage);
        var rows = stage.getCollection("payout_profiles").find().into(new ArrayList<>());
        assertEquals(1, rows.size());
        assertEquals(Set.of("_id", "encrypted"), rows.getFirst().keySet());
        assertFalse(rows.toString().contains("sample"));
        assertEquals(JAVA.length(), rows.getFirst().getString("encrypted").length(), "the format of the payments service");
        assertThrows(IllegalStateException.class, () -> work.profiles(db, stage), "a stage is never written twice");
        byte[] other = new byte[32];
        other[0] = 1;
        assertEquals(2, new Sealed(Base64.getUrlEncoder().encodeToString(other), NEXT).profiles(db, null).problems());
        assertThrows(IllegalArgumentException.class, () -> new Sealed(OLD, null));
    }

    @Test void gatewayKeysAreReportedForNewInput() {
        put("marketplace_settings", "{id:'billing', gateway:{credentials_encrypted:'gAAAAprivate'}}");
        assertEquals(Map.of("marketplace_settings.gateway.credentials_encrypted", 1L), problems("ENCRYPTED_FIELD"));
    }
}
