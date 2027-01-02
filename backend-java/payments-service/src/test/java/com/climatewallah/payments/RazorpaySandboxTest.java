package com.climatewallah.payments;

import java.time.*;
import org.bson.Document;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.springframework.test.context.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.climatewallah.payments.Billing.*;

/**
 * Runs the same journey with the provider's test mode. Needs an approved test account, see docs/phase05/README.md.
 * It never runs in CI, and the gateway refuses every key that is not a test key.
 */
@EnabledIfEnvironmentVariable(named="CW_PAY_ALLOW_RAZORPAY_SANDBOX",matches="true")
@EnabledIfEnvironmentVariable(named="CW_SANDBOX_KEY_ID",matches="rzp_test_.+")
@DisabledIfEnvironmentVariable(named="CI",matches=".+")
class RazorpaySandboxTest extends ProviderCase {
    @DynamicPropertySource static void props(DynamicPropertyRegistry p) {
        common(p,"cw_pay_preview_x"+uid().substring(0,8));
        p.add("CW_PAY_PREVIEW_X_ACCOUNT",()->System.getenv().getOrDefault("CW_SANDBOX_X_ACCOUNT",""));
    }
    @Override long waiting() { return 10_000; }
    @BeforeEach void live() throws Exception { keys(System.getenv("CW_SANDBOX_KEY_ID"),System.getenv("CW_SANDBOX_KEY_SECRET")); }

    @Test void checkoutAndRefund() throws Exception {
        var open=checkout();
        server.page=open;
        System.out.println("Pay with a test card within 15 minutes: http://127.0.0.1:"+server.port()+"/pay");
        var end=Instant.now().plus(Duration.ofMinutes(15));
        while (server.proof==null && Instant.now().isBefore(end)) Thread.sleep(1000);
        assertNotNull(server.proof,"no test payment was made");
        call("POST","payments/verify","client",new Document(server.proof).append("razorpay_signature","0".repeat(64)),400);
        call("POST","payments/verify","client",server.proof,200);
        assertEquals("paid",order().get("status"));
        refundJourney();
    }
    @Test @EnabledIfEnvironmentVariable(named="CW_SANDBOX_X_ACCOUNT",matches=".+")
    void transfer() throws Exception {
        var input=earning();
        var batch=call("POST","admin/portal/payouts","admin",input,200);
        assertTrue(batch.getString("razorpay_payout_id").startsWith("pout_"));
        recover();
        System.out.println("Transfer "+batch.get("razorpay_payout_id")+" is "+b.payouts.find().first().get("status"));
        assertFalse(Payouts.FAILED.contains(b.payouts.find().first().get("status")));
    }
}
