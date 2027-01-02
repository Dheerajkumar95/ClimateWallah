# Contract comparison

Runs the same requests against the existing FastAPI application and the Java services, each on its own seeded, disposable MongoDB databases, and compares the results. Nothing here is packaged with a service.

## Run

```sh
mvn -f backend/java/pom.xml package -DskipTests
python3 -m pip install -r backend/python/requirements.txt
bash backend/java/contracts/verify.sh
```

A MongoDB without authentication must listen on 127.0.0.1:27017. The databases are named `cw_ci_contract_*` and `cw_*_preview_ct*`, and each run drops its own at the end. To look at one flow use `python3 run.py --only flows --scenario money --out result.json --logs logs`. Add `--books` to check the records that FastAPI wrote with the [migration tool](../README.md#section-08--mongodb-rehearsal): receipts, plans, earnings and payouts must agree, and every sealed payout profile must open. `verify.sh` does this for the payment flows. Add `--plans plans.json` to record the MongoDB query plans of the Java services.

## Safety

* No provider can be reached. The proxy address is closed, no credential is present, email and external AI are off.
* Payment flows use a loopback fixture with synthetic keys. The Java service accepts only such keys.
* The seed holds invented people at example.org. Never point the tool at a restored production database.

## What is compared

Status, field names, value types, values, nulls, order, pagination, cookies, content type, disposition and cache headers, file content, CSV cells, workbook cells, and every record written, changed or removed by the request. Random identifiers, times and generated numbers are replaced by stable marks before the comparison.

* `sweep.py` calls all operations as every principal: anonymous, client, another client, reviewer, second reviewer, auditor, main administrator, and administrators with view, manage, no and blocked grants. It also sends unknown identifiers, empty and malformed input, and changes without a CSRF token.
* `scenarios*.py` hold complete flows with arranged states, repeats, stale versions and denied callers.
* `accepted.py` lists each reviewed difference with its reason. Any other difference fails the run. Do not add a rule only to make a run pass.
* `matrix.py` writes `docs/phase02/contract-matrix.json`. `--check` fails if an operation is compared less than the committed matrix says.
* `messages.py` checks the rejection texts that Java shares with FastAPI, `../access_fixtures.py` the delegated access decisions. Both need `--write` after a reviewed change to the Python code.

## Status words in the matrix

| Status | Meaning |
|---|---|
| pass | At least one successful request and its refusals behave the same, apart from the listed reviewed differences. |
| refusals only | Only rejected requests were compared. The reason is in the Section 09 document. |
| differs, untested | Must not be present in a committed matrix. |
