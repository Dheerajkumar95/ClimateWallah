# The rehearsal

`deploy/docker/rehearse.py` plays the complete go-live on one machine with invented records, and GitHub Actions repeats it (job `installation`). It takes about six minutes.

```bash
mvn -q -f backend/java/pom.xml package -DskipTests
docker run -d --name rehearsal-mongo -p 127.0.0.1:27017:27017 mongo:8.0      # the database of the old site
deploy/docker/cw init && deploy/docker/cw build
CW_MONGO_CONTAINER=rehearsal-mongo python3 deploy/docker/rehearse.py --out results.json
```

## What it does

1. FastAPI fills a database through its own pages: projects, audits, files, certificates, payments of a stand-in, accounts of every role.
2. The backup script saves it. `cw` loads, reviews, imports and compares it, then starts the containers.
3. Eleven kinds of account and a visitor open every readable page address on both sides. The answers are compared field by field, and stored files byte by byte.
4. Each of the three applications gets another release and goes back, while the other two, the containers and the sign-ins stay as they are. An incomplete release is refused.
5. People work on the new site: a message with a file, an enquiry, a verification document. A backup is made and restored elsewhere, and the common network is restarted.
6. Everything goes back to FastAPI. FastAPI runs on the returned records and shows the old files and the new ones.

## Differences that remain on purpose

| Where | Why |
| --- | --- |
| Paid mode and gateway keys | The import switches payments off |
| Deleted drafts | Some FastAPI pages for administrators still count them, Java does not |
| Certification types | Java keeps a published checklist open while its next version is a draft |
| Certificate and docket PDF | FastAPI fails to build them for the present checklist. Java makes them |
| Internal fields in lists of people | No page reads them, so Java does not send them |

All other reviewed differences are those of the contract comparison (`backend/java/contracts/accepted.py`).

## What it found

These errors were corrected before this was handed over:

- The image had no template for the energy workbook, so its download failed. The image build now stops when the template is missing.
- Several records can name the same file. The import stopped there, because only one of them would have found it.
- After a crash of the common network, the services kept running without a connection. `cw start` now restarts them.
- MongoDB removes expired limits on its own. One that expired during the import could have stopped it. The migration tool now pauses this.
- The list of projects of a reviewer had another order than in FastAPI.

## What it does not prove

- **Real records.** Old data can have forms that the invented data does not. `cw review` and the import on a test server show them.
- **Time and size.** The data is small.
- **The real server**: its Nginx, certificate, firewall, memory and disk.
- **Mail, Gemini, SMS and Razorpay** with real accounts.
- **All pages in a browser on the containers.** The complete browser journeys run against the same services outside of containers, in their own jobs. On the containers, a browser opened one or two pages each as visitor, client, reviewer and administrator.

Tried by hand on 1 January 2027, not part of the script: after a restart of Docker all containers came back on their own, and `cw database`, `cw start` and `cw smoke` passed. The Nginx states passed in front of the running containers (`deploy/docker/host/test.sh PORT`). A portal built with `CW_PROFESSIONAL_KYC=false` was released and rolled back while the services ran: the verification pages went and came back. The systemd units were not run.
