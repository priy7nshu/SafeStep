# Putting this on GitHub, privately

The goal: **one trusted friend** can read and continue the code. Nobody else.

## Before you upload: what is and is not in this folder

Already handled for you:

- No signing keystore (`.jks`) and no keystore password. The app builds
  unsigned until *you* add your own key.
- No API keys. The optional Google AI key is typed into the app at runtime.
- No names, emails, phone numbers, home addresses, screenshots or document files.
- No built APK, no Gradle caches, no `.gradle/` or `build/` folders — the
  `.gitignore` in this folder keeps them out.

So this folder is safe to push **as long as you keep the repository private**.

## Step 1 — create the repository

1. Sign in at github.com.
2. **New repository** (the `+` at the top right).
3. Name it something like `safestep`.
4. Choose **Private**. Do not tick "Add a README" (this folder already has one).
5. **Create repository**.

## Step 2 — upload this folder

Easiest way, no command line:

1. On the new empty repository page, click **uploading an existing file**.
2. Drag the **contents** of this `safestep-repo` folder (README.md, docs,
   firmware, android, .gitignore) into the page.
3. Wait for the upload, write "first upload" as the message, and click
   **Commit changes**.

If you prefer the command line, from inside this folder:

```bash
git init
git add .
git commit -m "SafeStep: firmware, app and documentation"
git branch -M main
git remote add origin https://github.com/<your-username>/safestep.git
git push -u origin main
```

Before the first push, check that nothing private slipped in:

```bash
git status --short
grep -rn -i "gofile\|password\s*=\s*\"" . --exclude-dir=.git
```

The only expected match is the comment text in `app/build.gradle.kts`, which
explains how to add a key — not an actual password.

## Step 3 — add your friend as a collaborator

1. Repository → **Settings** → **Collaborators** (or "Manage access").
2. **Add people** → type your friend's GitHub username → choose
   **Write** access (so he can push changes, not just read).
3. He accepts the email invitation, then he can clone it:

```bash
git clone https://github.com/<your-username>/safestep.git
```

## Step 4 — tell him where to start

Send him this order:

1. `README.md` — what the project is and how to build both halves.
2. `docs/CONTINUE_HERE.md` — what works, what does not, what to do next.
3. `docs/PROTOCOL.md` — the Bluetooth messages and every buzz code.
4. `docs/SOFTWARE.md` — every app file, and the six rules not to break.
5. `docs/HARDWARE.md` — parts, wiring and flashing.

## Keeping it safe later

- **Never commit** `safestep-release.jks`, `keystore.properties`, any `.env`
  file or any API key. `.gitignore` already blocks them; do not force-add them.
- If a key ever does get pushed, treat it as leaked: make a new key, and remove
  the old file from the history (or delete the repository and re-upload).
- Keep the repository **private**. If it becomes public, anyone can read it and
  reuse it, and there is no licence granting that.
- GitHub Pages is not needed here and should stay off: this is an app, not a
  website, and the build files are not meant to be served.
- Only give access to people you actually trust with a device meant to guide
  someone at a crossing. Someone changing the warning logic can hurt a person.
