# Phase 05: payments, refunds and payouts

Based on PR #47. FastAPI stays the only production backend. Payments stay off. No real key, order, payment, refund, transfer, account or production record was used, and no page of the React application changed.

## State

| Part | State |
|---|---|
| Checkout, signed events, recovery, refunds, payouts on a simulated provider | Done and tested |
| Reconciliation of receipts, plans, refunds, earnings, payouts and sealed values | Tool done. Tested on synthetic records and on records written by FastAPI in the contract run. Not run on a copy of production |
| Razorpay and RazorpayX test account | **Not done.** Needs approved test credentials. The run is prepared, see below |
| Tax invoice, refund terms, prices | Reviewed. Needs decisions of the owner, see below |

The simulated provider follows the public documentation of Razorpay. It proves the logic of the application, not the behavior of the real service.

## What changed in the Java services

### Nothing stays open after a crash, a timeout or a lost event

`Recovery` checks open records every ten minutes. It only reads from the provider, then uses the same transitions as the signed events.

| Situation | Before | Now |
|---|---|---|
| Customer paid, browser closed, event lost | Order stayed open | Payment is found and applied once |
| Payment captured but the project cannot take it | Every repeated event was refused. A provider switches such a webhook off after 24 hours | The event is accepted, the payment is kept as "needs attention" and tried again |
| Service stopped before the provider answered the new order | Checkout of this project stayed blocked | Checkout is free after ten minutes |
| Answer to a refund lost | Refund stayed "requested" | Its state is looked up by the request number |
| Service stopped while earnings were reserved | Earnings stayed locked | Earnings are released if no transfer was requested |
| Answer to a transfer lost | Batch stayed open | Earnings stay reserved, the transfer is looked up by its reference |

### Refunds

* A refund that the provider refuses releases the order. An unclear answer keeps it reserved, and repeating the same request first looks for the existing refund. Money cannot go back twice.
* Money received for a checkout that was already closed, or for a deleted project, can now be refunded. A returned payment never activates a service later. The finance report counts it as collected and refunded.
* The administrator who asked for a refund is told if it fails.
* Orders without a stored key, such as receipts of the existing application, can be refunded only if the connected provider account confirms payment, order and amount.
* A customer whose payment arrives after the checkout was closed no longer sees a success message.

### Payouts

* A refused transfer releases the earnings. An unclear one keeps them reserved.
* The contact and bank account created at the provider are used again until the professional changes the details. A transfer waits if the balance is low. Both are as in FastAPI.
* Events of other payments and transfers of the same provider account are accepted and ignored.

### Receipts

The receipt now names customer, email, account, payment method and GST rate, and shows refund and net amount. Older receipts without a service text or with older amount fields are readable. The layout is unchanged and plain.

## Reconciliation before a data copy

`mongo-migration` has new checks in `RECONCILE` and the modes `SEALS` and `RESEAL`. See [backend-java/README.md](../../backend-java/README.md#section-08--mongodb-rehearsal).

1. Restore a sanitized snapshot on an isolated machine.
2. Run `RECONCILE`. Finish everything under OPEN in the existing application, explain every MONEY line.
3. Run `SEALS` with both keys. Every profile must open.
4. Enter the gateway keys again in the settings page. They are not converted.

## Checks

Run locally on 2026-12-31 with synthetic data.

| Check | Result |
|---|---|
| Java tests with MongoDB, RabbitMQ, Redis and the Python review worker | 205 passed, 2 skipped (they need the test account) |
| of these new | 19 for recovery, refunds, payouts and receipts, 4 for reconciliation |
| Packaged gateway smoke test, calculator parity, architecture audit | Passed |
| Contract comparison with FastAPI | 6,472 requests, 0 open differences |
| Browser: payment, refund, plans, payouts | 3 journeys, 53 steps, 0 open differences |
| Records written by FastAPI, read by the reconciliation | Only the inconsistencies that the seed contains on purpose |

The other browser groups were not repeated locally. CI runs all of them.

## Run with a Razorpay test account

Needs a test key (`rzp_test_`), and for transfers a RazorpayX test account. The gateway refuses every other key. Set the values in the environment, never in a file of this repository or in a chat.

```sh
export CW_TEST_MONGO=true CW_PAY_ALLOW_RAZORPAY_SANDBOX=true
export CW_SANDBOX_KEY_ID=...  CW_SANDBOX_KEY_SECRET=...  CW_SANDBOX_X_ACCOUNT=...
mvn -f backend-java/pom.xml -pl payments-service -am test -Dtest=RazorpaySandboxTest -Dsurefire.failIfNoSpecifiedTests=false
```

The test prints a local address. Open it on the same machine, pay with a test card of the provider, and the test continues with signature, confirmation, receipt and a partial refund. With `CW_SANDBOX_X_ACCOUNT` it also creates one test transfer. The account must capture payments automatically. The machine needs access to `api.razorpay.com`, and the browser to the checkout of the provider.

Not covered by this run: delivery of real webhooks, which needs a staging address that the provider can reach, and a transfer that ends as reversed, which is set in the provider's dashboard.

## Decisions that need the owner

1. **Tax invoice.** The Java document is a payment receipt, not a tax invoice. [Rule 46 of the CGST Rules](https://taxinformation.cbic.gov.in/content/html/tax_repository/gst/rules/cgst_rules/active/chapter6/rule46_v1.00.html) asks among others for name, address and GSTIN of the supplier, a consecutive number of at most 16 characters, the service code, the place of supply and the tax split. Receipt numbers of Java have 42 characters. A refund may need a credit note. Company details and the rules must come from the owner and the accountant.
2. **Refund terms.** Who may ask, until when, and what a refund ends. Today a refund keeps the service and the plan active, and does not change the earning of the professional.
3. **Delegated finance administrators.** Refund and cancel stay with full administrators. There is no button for them in the administration yet.
4. **Prices, plan fees and earnings** need approval before activation.

## Limits

* No provider account was used, so formats, limits and timing of the real service are not proven.
* A refund made directly in the provider's dashboard is recorded from its event. If that event is lost, it must be replayed there.
* After 20 checks a record is left for an administrator.
* IMPS and UPI have amount limits. A larger transfer is refused by the provider and must be paid manually.
* Tax deduction at source (TDS) for professionals is not calculated.
