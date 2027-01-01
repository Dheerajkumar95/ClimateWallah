# Rollback: back to FastAPI

FastAPI and its database are never changed by the cutover, so the way back is short. What matters is whether people used the new site.

An error only in the pages of the site, the portal or the administration is smaller than this document: `cw rollback site|portal|admin` shows the release before it, without a stop.

## Way A: the site is still closed

Nothing is lost, because nobody could write.

1. `systemctl start <FastAPI service>` and check `curl http://127.0.0.1:8000/api/health`.
2. `host/switch fastapi`.
3. `cw stop`. Keep the data for the search of the reason.

About two minutes.

## Way B: people already worked on the new site

Records since the opening exist only in Java. Choose with the owner:

- **B1, keep the new records.** They are carried back. The site is closed in the meantime.
- **B2, give them up.** Steps of way A. Every message, project, file and account made since the opening is missing. Only for the first minutes.

B1:

| | Step | Command |
| --- | --- | --- |
| 1 | Close the site | `host/switch maintenance` |
| 2 | Back up the new state | `cw backup` |
| 3 | Stop the services, start only the database | `cw stop`, `cw database` |
| 4 | Write all records for FastAPI | `cw return /var/backups/climatewallah-return` |
| 5 | Restore them **as a new database** beside the old one | `mongorestore --archive=FILE --gzip --stopOnError --nsFrom 'climatewallah_return_<CW_RUN>.*' --nsTo 'climatewallah_back1.*'` with the account of the FastAPI MongoDB |
| 6 | Point FastAPI to it | `DB_NAME=climatewallah_back1` in its `.env`. Keep a copy of the former file |
| 7 | Start FastAPI | `systemctl start <FastAPI service>`, then check the health address, one sign-in, one old file and one new file |
| 8 | Open the site | `host/switch fastapi` |

The former FastAPI database stays as it was. Setting `DB_NAME` back leads to way B2.

If `cw return` stops, it names the reason and writes no file. Then decide between B2 and a repair with the site closed.

### What B1 does not carry back

- Everybody signs in again.
- FastAPI has no pages for verification (KYC), role changes and edited files. The records and files travel back with everything else and wait in the database, where FastAPI ignores them. A later second cutover finds them again, if `CW_PAY_KEY` is still the same.
- A person whose role was changed has the new role in FastAPI. A professional who was approved by verification is approved there. One whose check is still open needs the old way of approval in the meantime.
- The delivery state of mail does not return, so a letter that was waiting is not sent.
- PDF files that Java issued for certificates. The official record returns, and FastAPI creates its PDF from it when somebody opens it.
- Reviewed differences stay: numbers, names and decisions are the same, a PDF can look different.

Payment settings come back as they were in FastAPI before the change.
