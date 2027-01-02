# Browser comparison

Plays complete journeys in Chromium with the unchanged production build of the React application. One browser works against FastAPI, a second one against the Java services. Both do the same step at the same time, each on its own seeded, disposable MongoDB databases, and every step is compared. Nothing here is packaged with a service.

## Run

```sh
(cd frontend && npm ci --legacy-peer-deps && npm run build)
mvn -f backend/java/pom.xml package -DskipTests
python3 -m pip install -r backend/python/requirements.txt playwright==1.63.0 pypdf==7.4.2 pillow
python3 -m playwright install --with-deps chromium
bash backend/java/browser/verify.sh results
```

A MongoDB without authentication must listen on 127.0.0.1:27017. `verify.sh results people finance` plays only these groups: `control`, `pages`, `people`, `projects`, `energy`, `finance`. For one journey use `python3 main.py "password recovery" --out result.json --shots shots --logs logs`.

The run needs `openssl` for a certificate that exists only during the run, and several GB of memory for the two backends and browsers.

`verify.sh results editing` plays the file editor. FastAPI does not have it, so only the Java side plays, and each step must be free of browser errors, refused requests and horizontal overflow. It needs a build with `REACT_APP_FILE_EDITING=true`. `planner.py` starts the real AI worker with fixed answers in place of the provider.

`verify.sh results kyc` plays the verification of a reviewer and the change of a role in the same way. It needs a build with `REACT_APP_PROFESSIONAL_KYC=true`. All people, numbers and documents are invented. The journey also fails if a request of the browser contains the full Aadhaar number.

`verify.sh results stages` creates a project for pre-certification, for certification and for both, and checks that each requirement asks for the documents of the chosen stages only. FastAPI knows one stage, so only the Java side plays. It also walks from the "Professional" menu entry of the website to both applications, and opens the reviewer popups of the administration. Any build will do.

## Safety

* All sites, the mailbox and the payment provider listen on loopback. The seed holds invented people at example.com and example.org.
* The mailbox keeps every letter of both backends. No letter leaves the machine. The Java services write only to the listed synthetic addresses.
* The payment window is a stand-in. It is served in place of the script of the provider, and both backends talk to the loopback fixture of the contract comparison. No money can move.
* External AI is off. Never point the tool at a restored production database or a public site.

## What is compared at every step

| Kind | Content |
|---|---|
| text, forms | Visible text, and every input, choice and button with its value and state |
| picture | Full page screenshots. More than 0.4 % different pixels is a difference |
| toasts, console | Short messages and browser errors |
| reads, changes | API requests of the page with their status. Changes must also have the same order |
| path, title, wide | Address, page title and horizontal overflow |
| letters | Recipient, subject, words and attached files of every mail except codes, which are random |
| storage | Every record that was written, changed or removed since the last step, as in the [contract comparison](../contracts/README.md) |

Random identifiers, codes, receipt numbers and times are replaced by stable marks. A clock time may differ by three minutes, not by a time zone. The periodic session renewal and the periodic look for new notices are left out, because they depend on the clock. For the same reason the slides of the home page stand still.

`reviewed.py` lists each reviewed difference with its reason. Entries marked OPEN GAP or OPEN DECISION are not solved. For stored records the reviewed list of the contract comparison is used too. Any other difference fails the run. Do not add a rule only to make a run pass.

`control.py` changes the Java side on purpose: a name, the colors, an extra request, a console error, a stored record and a letter. It fails if one of these is not reported, or if the untouched step reports anything.

## Files

* `main.py` starts both backends and plays the chosen journeys. With `--second-build` the Java side serves another frontend build, to compare two frontends. It may be the single build or the folder of `npm run build:apps`. `verify.sh` takes it from `CW_SECOND_BUILD`, and GitHub Actions sets it to the separate applications. `verify.sh` plays the groups one after another.
* `pair.py` keeps both browsers in step, compares and records. `site_pair.py` serves the build over HTTPS and holds the mailbox.
* `tour.py` opens the pages of every role on a desktop and a phone size. `people.py`, `projects.py`, `energy.py` and `finance.py` hold the journeys.
