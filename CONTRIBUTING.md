# Working on ClimateWallah

`main` is what the live site runs. Nobody pushes to it. Every change arrives through a pull request that the owner merges.

## For developers

First time: [set up the project on your computer](docs/local-setup.md).

1. Start from the newest `main` with a branch for one topic:
   ```bash
   git switch main && git pull
   git switch -c fix/short-name
   ```
2. Change, test on your own computer and commit. Write in the message what changes for the user.
3. Push the branch and open a pull request into `main`. Say what changed, how you tested it, and add pictures for a visible change.
4. Wait for the checks. A red check is corrected in the same branch. Do not skip or remove a test to make it green.
5. If GitHub shows a conflict, run `git fetch origin && git merge origin/main` in your branch, solve it and push.

### Never in the repository

It is public. Keep out passwords, keys, `.env` and `settings.env` files, customer data, real bills and documents, and the address of the server. If a password was pushed, change the password. Deleting the file is not enough.

### Where things are

| Part | Folder | Read first |
| --- | --- | --- |
| Website, portal and administration | `frontend/` | [Separate applications](docs/frontend/microfrontends.md), [rules for screens](docs/frontend/interface-rules.md) |
| Java services | `backend/java/` | [Overview](backend/java/README.md) |
| AI analysis in Python | `backend/python/` | `backend/python/app/energy/ai_worker.py` |
| Installation | `deploy/docker/` | [Operation](docs/go-live/README.md) |

New server functions belong in Java. The rest of `backend/python/` is the former site. It stays as the way back.

## For the owner

**Merge** when all checks are green, there is no conflict, and you understand the description. Use "Create a merge commit". Merging alone does not change the live site.

**Update the live site** afterwards, as root on the server, at a quiet hour:

```bash
sudo /opt/climatewallah/deploy/docker/host/server update
```

It lists the new changes, builds them while the site keeps running, makes a backup and switches. The site pauses for about a minute. If the new version does not start, the former one comes back by itself.

| Command | Use |
| --- | --- |
| `server check` | Is everything well? Changes nothing |
| `server undo` | The version before the last update again. Records stay |

Nobody edits files on the server. An update refuses to run when somebody did.

### Settings on GitHub, once

- Settings > Collaborators: invite each person with their own account. Give the role "Write", not "Admin", where GitHub offers the choice.
- Settings > Rules > Rulesets, for the branch `main`: require a pull request with one approval, and block force pushes and deletion. Add the owner to the bypass list, because nobody can approve an own pull request.
- Settings > General > Pull Requests: "Automatically delete head branches".

Only the owner needs access to the server.
