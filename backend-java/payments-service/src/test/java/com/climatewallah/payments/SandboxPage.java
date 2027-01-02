package com.climatewallah.payments;

import org.bson.Document;

/** The provider's own checkout with a test key. It sends the signed result back to the waiting test. */
final class SandboxPage {
    private SandboxPage() {}
    static String html(Document order) {
        return """
                <!doctype html><meta charset="utf-8"><title>Razorpay test payment</title>
                <h1>Test payment</h1><p>Use a test card of the provider. No money moves.</p><button id="pay">Pay</button><p id="state"></p>
                <script src="https://checkout.razorpay.com/v1/checkout.js"></script>
                <script>
                const options = %s;
                options.handler = async proof => {
                  await fetch("/proof", {method: "POST", body: JSON.stringify(proof)});
                  document.getElementById("state").textContent = "Paid. You can close this page.";
                };
                document.getElementById("pay").onclick = () => new Razorpay(options).open();
                </script>""".formatted(new Document("key",order.get("key_id")).append("order_id",order.get("order_id")).append("amount",order.get("amount"))
                .append("currency","INR").append("name","ClimateWallah test").toJson().replace("<","\\u003c"));
    }
}
