# The project on your own computer

For a new team member. You get the whole application with invented people and projects: website, client portal, reviewer and auditor portal, and administration. It is separate from the live site. You need no password, `.env` file or data of the live site, so do not ask for them.

## 1. What the computer needs

- 16 GB of memory (8 GB is tight) and 30 GB of free disk.
- Windows 10 or 11, or Ubuntu. A Mac is not tested.
- A GitHub account that accepted the invitation to this repository.

## 2. Programs, once

**Windows**

1. Open PowerShell as administrator, run `wsl --install -d Ubuntu-24.04`, and restart the computer. Ubuntu opens and asks for a new user name and password.
2. Install [Docker Desktop](https://www.docker.com/products/docker-desktop/). In Settings > Resources > WSL integration switch on `Ubuntu-24.04`.
3. Install [VS Code](https://code.visualstudio.com/) with the extension "WSL".

Type every command below in the **Ubuntu** window, not in PowerShell.

**Ubuntu on the computer itself:** install [Docker Engine](https://docs.docker.com/engine/install/ubuntu/) and add yourself to the group `docker`.

**Both**, in the Ubuntu window:

```bash
sudo apt update && sudo apt install -y git curl openssl
curl -fsSL https://deb.nodesource.com/setup_22.x | sudo -E bash -
sudo apt install -y nodejs gh
gh auth login
git config --global user.name "Your Name"
git config --global user.email "you@example.com"
```

For `gh auth login` choose GitHub.com, HTTPS, Yes, and "Login with a web browser".

## 3. Get the code and start

```bash
cd ~
git clone https://github.com/Dheerajkumar95/ClimateWallah.git
cd ClimateWallah
deploy/docker/local start
```

The first start takes 15 to 30 minutes. It ends with `READY` and the addresses:

| Open | Sign in with |
| --- | --- |
| http://localhost:8088 | The website, no sign-in |
| http://localhost:8088/admin/login | `admin` |
| http://localhost:8088/portal/login | `client1@gmail.com`, `reviewer1@gmail.com` or `auditor1@gmail.com` |

The password of all of them is `Local-Test-2027`. It works only on your computer.

## 4. Change pages and see it at once

```bash
cd ~/ClimateWallah/frontend
npm install --legacy-peer-deps      # once, and after a change of package.json
npm run start:local
```

Open http://localhost:3000. Each saved file shows in the browser after some seconds. The data comes from the installation of step 3, so keep that running. `code ~/ClimateWallah` opens the project in VS Code.

| You changed | Then run, in `~/ClimateWallah` |
| --- | --- |
| `frontend/` | Nothing, look at http://localhost:3000 |
| `backend/java/` | `deploy/docker/local build java` |
| `backend/python/` (AI analysis) | `deploy/docker/local build ai` |

## 5. Send your work

Never work in `main`. Each topic gets a branch:

```bash
git switch main && git pull
git switch -c fix/short-name
# change, look at it in the browser
(cd frontend && npm run typecheck)
git add -A && git status            # read the list: no passwords, no .env, no real documents
git commit -m "What changes for the user"
git push -u origin fix/short-name
gh pr create --base main --web
```

Describe the change, how you tested it, and add a picture for a visible change. Wait for the checks and correct a red one in the same branch. The owner merges and updates the live site. The rules are in [CONTRIBUTING.md](../CONTRIBUTING.md).

## 6. Every day

| Task | Command |
| --- | --- |
| Start, also after `git pull` or a new branch | `deploy/docker/local start` |
| Stop, records stay | `deploy/docker/local stop` |
| What runs | `deploy/docker/local status` |
| Messages of a part | `deploy/docker/local logs certification` |
| Delete the local records and begin with new samples | `deploy/docker/local reset`, then `start` |

## What does not work locally

- No email leaves the computer. A new registration needs a code by email, so use the sample accounts.
- Gemini and payments are off. The AI pages show this.

## When something fails

| Message | Do this |
| --- | --- |
| `Docker does not run` | Start Docker Desktop and wait until it says "running" |
| `port is already allocated` | Another program uses port 8088. Stop it |
| `the build of … failed` | Run `start` again. If it repeats, send the last 30 lines of `.local/build.log` |
| A part stops again and again | Give Docker more memory: put `[wsl2]` and `memory=10GB` in `C:\Users\<name>\.wslconfig`, then `wsl --shutdown` |
