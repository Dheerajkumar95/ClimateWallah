# Verification of reviewers and auditors

Reviewers and auditors register, fill in one verification form and send it. An administrator checks it and approves it, rejects it or asks for changes. A person who registered for the wrong role can have the role corrected. Based on PR #52 with PR #50 merged in. Tested on disposable local services with invented people.

## State

| Part | State |
|---|---|
| Registration, form, documents, check, decision | Done. Java tests, and played in a real browser on desktop and phone size |
| Fields defined by the Super Admin | Done, same checks |
| Role change | Done, same checks |
| Codes by SMS | Done and switched off. Tested with a stand-in for MSG91 |
| Codes by SMS with a real company | **Not done.** No company is chosen and no key exists |
| Production | **Not available there.** FastAPI is still the production backend and does not have these operations |

The pages appear only in a build with `REACT_APP_PROFESSIONAL_KYC=true`. Without it registration and the account pages stay as they were. Switch it on together with the Java services.

## The way through

1. The person registers as reviewer or auditor. New questions: alternate mobile number (optional), gender, citizenship. A code by email confirms the address and the account opens.
2. The account asks for the verification. The form can be saved and continued later.
3. After sending, the form is locked and shows "Under review". Administrators with access to people get a notice.
4. The administrator sees each document as a picture beside the typed values and marks it "Correct" or asks for a new copy with a reason. Approval is possible only when all documents are marked correct.
5. "Ask for changes" opens the form again. Accepted documents stay locked, so only the wrong ones are sent again.
6. The person gets each decision as a notice and by email, and can read the history.

A professional who was approved before this form existed keeps working while the form is checked.

## What the form asks

| Part | Mandatory | Optional |
|---|---|---|
| Person | Name as on the ID, date of birth (at least 18 years), gender, citizenship, mobile number | Alternate mobile number |
| Address | Street, city, state, PIN, country | Landmark |
| Identity | Masked Aadhaar, passport, driving licence or voter ID | Passport-size photo |
| Money | Bank account and IFSC. For Indian citizens the PAN and a copy of the PAN card | UPI ID, cancelled cheque or passbook page |
| Education | Class 10, class 12 or diploma, graduation | Experience certificate |
| Declarations | Details are true, independence and confidentiality, use of the data | |

The Super Admin opens **Verifications > Form fields** to add a field, for example LEED, WELL or IGBC, and chooses the role, a document or a text answer, whether it is mandatory, and whether it needs a certificate number and expiry date. Standard fields can be made optional or switched off. A form that was already sent keeps the list of fields it was sent with.

## Aadhaar

UIDAI tells companies outside its own system not to store the full number and to keep only copies with the first eight digits hidden.

* The person types and sees all twelve digits. The browser checks the last digit, which finds typing mistakes. It does not prove that the number exists.
* Only the last four digits are sent and stored. Everyone else sees `XXXX XXXX 1234`.
* A photo opens in a window where the person covers the first eight digits. The covered copy is made in the browser. The original photo does not leave the device. A PDF has to be the masked Aadhaar from UIDAI.
* The server refuses a full number in text fields, file names and the text of a PDF. It **cannot read a number inside a picture**. The administrator has to ask for a new copy when a picture shows more than four digits.
* Aadhaar is a choice. Another identity document is always accepted.

## One person, one account

One email address has one role. Mobile number, PAN, bank account and UPI ID of another professional are refused when that person is approved or has sent the form. An unfinished or rejected form does not block the real owner. The refusal does not say whose number it is. The administrator also sees accounts with the same name and date of birth, the same file, the same certificate number, the same last four characters of an ID, or a client with the same mobile number. These are hints and decide nothing.

PAN, bank account and UPI ID are stored encrypted. An administrator sees the last characters. "Show full numbers" and opening a file are recorded in the activity log.

## Wrong role

1. The person sends a request with a reason, the details of the other role and up to five documents.
2. An administrator with access to people recommends it or not.
3. The Super Admin approves it, rejects it or asks for changes. A delegated administrator cannot decide.
4. The person reads a declaration and agrees. Only now the role changes, with a new public ID. All sessions end and the verification form opens again for the new role.

A person with unfinished assigned work or a suspended account cannot change the role. The old and new ID, the dates, the declaration and everyone who decided stay in the history.

## Codes by SMS

The **Verify** button beside the mobile number exists only while the switch is on. Then a verified number is mandatory. The Super Admin opens **Verifications > Mobile verification**, chooses the company, types the key and switches it on. The key is stored encrypted and never shown again. The code is made and checked by the company and is never stored here.

Limits: one code per minute, five codes a day for a person and for a number, five attempts per code.

MSG91 is built in. For another company add one component that implements `SmsProvider` (name, settings, send, check). It then appears in the list, and nothing else changes. Indian companies need an approved DLT template first. Until the go-live only the numbers in `CW_SMS_PREVIEW_RECIPIENT` can receive a message.

## Not included

* No automatic check with UIDAI, the income tax department, a bank or an education board. A person compares the documents.
* No rule yet for how long documents of rejected people are kept. Nothing is deleted automatically.

## Checks

```bash
cd backend-java && CW_TEST_MONGO=true mvn -pl payments-service -am test -Dtest=KycHttpTest -Dsurefire.failIfNoSpecifiedTests=false
cd frontend && npx craco test --watchAll=false src/kyc
REACT_APP_PROFESSIONAL_KYC=true npm run build && bash ../backend-java/browser/verify.sh results kyc
```
