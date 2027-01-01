# Walkie — push-to-talk walkie talkie for Android

Walkie is a simple Zello-style push-to-talk app: search for a person, hold the big PTT circle, talk, and release so they can reply.

This first version has a real Node.js backend (accounts, email confirmation, Google sign-in, presence, friends, blocking, and live audio relay) and a native Android app. See [ARCHITECTURE.md](ARCHITECTURE.md) for the API, WebSocket protocol, and data model.

![Walkie main screen](docs/screenshots/01-main.png)

More screenshots are in [docs/screenshots](docs/screenshots): search, friend added, transmitting (red), listening (amber), offline, menu, profile, and blocked.

## What is in this folder

| Path | What it is |
| --- | --- |
| `dist/Walkie-debug.apk` | The installable debug APK, signed and ready to sideload |
| `backend/` | Node.js server, SQLite storage, tests, and `.env.example` |
| `android/` | Kotlin + Jetpack Compose Android project (Gradle wrapper included) |
| `Dockerfile`, `render.yaml` | One-click Render Blueprint for the backend with a persistent disk |
| `ARCHITECTURE.md` | Architecture, HTTP API, WebSocket protocol, and data model |
| `docs/screenshots/` | Screenshots from the Android 11 emulator test |

## Install the APK on your phone

The backend is **not deployed yet**. The APK works as soon as you deploy the backend and enter its address in the app.

Public download link: **[Walkie-debug.apk](https://walkie-apk-9v37ip-preview.freebuff.site/Walkie-debug.apk)** (11.5 MB)

Source files for GitHub (everything except build output, `node_modules`, and secrets): **[Walkie-source.zip](https://walkie-apk-9v37ip-preview.freebuff.site/Walkie-source.zip)**

1. Open the link on your phone.
2. Allow installs from your browser when Android asks.
3. Tap **Install** on the downloaded file.
4. Open **Walkie**, tap **Server settings**, enter your backend URL, and tap **SAVE**.

Use an `https://` server address. The app rejects plain `http://` except for local test addresses. If Play Protect says it does not recognise the app, tap **Install anyway** (this is a debug build, not a Play Store build). Install the same APK on the second phone and enter the same server address there.

The public link is served by the small static site in `apk-site/` (manifest: `deploy.json`). The same APK is in `dist/Walkie-debug.apk`; `apk-server.mjs` serves it locally on port 3001 for the preview panel.

The APK is built for Android 8.0 and newer. It is signed with a debug key. Its signing certificate SHA-1 (needed for Google Sign-In below) is:

```
7D:F4:BA:39:FE:46:34:75:41:13:62:D4:AD:54:AB:A6:29:26:B3:F9
```

Package name: `com.scott.walkie`.

The server address is `/api/config` driven: Google sign-in turns on as soon as you add the Google key on the server. You do not need to rebuild the APK for Google sign-in or email.

## Deploy the backend (one time)

The server is one small Node.js service. SQLite data lives in a single file, so the host needs a persistent disk. `render.yaml` creates a paid **Starter** web service with a 1 GB disk at `/data`; Render's free web services do not keep a disk.

1. Put this project in a GitHub repository (private is fine). Do not commit `backend/.env` or any real keys.
2. In [Render](https://dashboard.render.com), choose **New → Blueprint**, connect the repository, and apply `render.yaml`.
3. Wait for the deploy. Open the service URL and check that `/healthz` returns `{"ok":true,...}`.
4. Copy the service URL. That is the address to enter in the app's **Server settings**.

`render.yaml` sets `JWT_SECRET` (auto-generated), `DATA_DIR=/data`, and `NODE_ENV=production`. Files are stored in `/data/walkie.db` and survive redeploys. Render provides `RENDER_EXTERNAL_URL`, so email links use the service URL automatically.

On any other Docker host, build the root `Dockerfile`, mount a persistent volume at `/data`, expose port `8080`, and set `JWT_SECRET`, `PUBLIC_URL=https://your-server.example`, and `DATA_DIR=/data`. `PUBLIC_URL` is required in production and must be the public HTTPS origin of the server. Terminate HTTPS in front of it; the app uses `wss://` when the server URL starts with `https://`.

Add optional settings in **Render → your service → Environment**. The service redeploys automatically after you save variables.

### Email setup (required for email/password sign-up in production)

In production, email settings are required before email/password sign-up works. Without them, the server rejects email/password sign-up with a clear message and does not create an account; Google sign-in still works if configured. Local development is different: when `NODE_ENV` is not `production`, the server returns the confirmation token to the app, so the **Confirm email now** button appears. Production never returns that token.

Pick **one** email option and add these variables on the Render service:

**Option A — Gmail SMTP (easiest, no domain needed)**

1. Turn on 2-Step Verification on the Google account.
2. Go to **Google Account → Security → App passwords**, create an app password named "Walkie", and copy the 16-character password.
3. Add:

| Variable | Value |
| --- | --- |
| `SMTP_HOST` | `smtp.gmail.com` |
| `SMTP_PORT` | `465` |
| `SMTP_SECURE` | `true` |
| `SMTP_USER` | your Gmail address |
| `SMTP_PASS` | the 16-character app password (no spaces) |
| `MAIL_FROM` | your Gmail address |

Gmail has daily sending limits. That is fine for a two-person first version.

**Option B — Resend**

1. Create a Resend account and verify a sending domain.
2. Add:

| Variable | Value |
| --- | --- |
| `RESEND_API_KEY` | your Resend API key |
| `MAIL_FROM` | `Walkie <no-reply@your-verified-domain>` |

With either option the server sends: the sign-up confirmation link, a resend link, a confirmation link to a new email address, and a notice to the current email after a password change. The link opens a page with a **Confirm email** button. Opening the link alone does not confirm anything.

### Google Sign-In setup

1. In [Google Cloud Console](https://console.cloud.google.com), create or select a project.
2. Go to **APIs & Services → OAuth consent screen**. Choose **External**, fill in app name and support email, and add scopes `openid`, `email`, and `profile`. While the app is in **Testing**, add your Google accounts as test users (or publish the app).
3. Go to **APIs & Services → Credentials → Create credentials → OAuth client ID**.
   - Type: **Android**
   - Package name: `com.scott.walkie`
   - SHA-1: `7D:F4:BA:39:FE:46:34:75:41:13:62:D4:AD:54:AB:A6:29:26:B3:F9`
   - Name: `Walkie Android debug`
4. Create a second OAuth client ID.
   - Type: **Web application**
   - Name: `Walkie server`
   - No redirect URI is needed for ID-token sign-in. Create it and copy the **Client ID** (it ends in `.apps.googleusercontent.com`).
5. In Render → Environment, add `GOOGLE_CLIENT_ID` with that **Web** client ID. Do not put the Android client ID there. Do not rebuild the APK; it reads the client ID from `/api/config`.
6. On the phone, Google Play services must be installed and a Google account signed in.

The app asks Google for name, email, and phone number. Google always shares name and email. Newer Google sign-in versions often omit the phone number; if Google does not return one, the profile shows "Not provided" and the user can still be found by username or email.

If someone created an unconfirmed password account with the same email, Google sign-in claims that account for the real email owner. The old password, old sessions, live connections, and pending confirmation links are removed. A verified password account keeps its password when Google is linked.

If you rebuild the APK on another computer, its debug signing key changes. Run `keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android` to get the new SHA-1 and update the Android OAuth client. The delivered `dist/Walkie-debug.apk` uses the SHA-1 above.

## What works in this first version

Verified on an Android 11 emulator plus a second simulated phone (a Node WebSocket client):

- Sign-up with name, email, phone, unique username, password, and confirm password. Server validation and duplicate checks work.
- Email verification gate. With email configured, the server sends a link to `/verify-email?token=...` that opens a confirmation page with a button. In local development without email settings, the in-app confirmation button works instead.
- Email/password sign-in, sign-out, and staying signed in across app restarts.
- Search at the top by username, email, or phone. Results show **Chat** and a star with **Add friend → Friends added** (click again to remove).
- Left slide-out menu with **My Profile**, **Friends**, **Groups**, **Rooms**, **Blocked**, **Settings**, and **Sign out**.
- Background listening: a foreground service keeps the app connected when the screen is off or another app is open. A Walkie notification stays in the status bar with three buttons: switch **Available/Busy**, **Show floating** (floating button), and **Stop listening**. On the **Settings** page, rows show whether Microphone, Notifications, Unrestricted battery, and Display over other apps are granted, and tapping a row opens the right system screen. Each option has a **?** help dialog. Requires the microphone permission to start; Android can still stop the service if the battery setting is not allowed.
- Floating button: an over-other-apps button. Tap it to pick a friend, then press and hold it to talk. The **Pop up the floating button on a talk** option shows it when a one-to-one call arrives while the app is hidden, ready to talk back without opening the app. The floating button is hidden while the app is open.
- Available/Busy status: set it in **Settings** or from the notification. Busy tells friends you are busy. Direct calls to a busy user are refused, and group and room calls skip busy members.
- Profile phone number: all accounts, including Google accounts, can add or change the phone number from **My Profile**.
- Open rooms: open **Rooms** in the menu, type a room name, and tap **CREATE OR JOIN ROOM**. If no one is in that room, it starts for you. Other users who type the same name join the same room. No invite or friend link is needed. Tap **Talk** and hold PTT to talk to everyone in the room. **Leave** or **End chat** leaves the room. A room closes by itself when the last person leaves. Room names ignore case and extra spaces. A room is lost if the app disconnects.
- Groups: open **Groups** in the menu and tap **New group**. Give the group a name and tick the friends to add. Tap **Talk** to select the group, then hold PTT and every online member hears you. One person talks at a time. The owner can rename a group, change its members, or delete it. Members see group changes live. Only friends can be added. If a member is blocked, they do not hear that person in the group.
- Always-visible narrow right box with **Friends** and **Recent** lists. Both scroll. Usernames are black when online and gray when offline. Recent holds non-friends you have talked to.
- PTT circle: green when ready, red while transmitting, amber while listening. Press and hold to talk; release to let the other person reply. The **End chat** button above the circle clears the selected person, so a PTT tap cannot go to the wrong user by mistake.
- Offline target shows **User is offline** and the circle stays green.
- Half duplex is enforced on the server: while receiving, you cannot transmit to anyone; a busy target rejects a call; only the transmitter can release.
- Live audio: the app captured 243 frames (about 4.9 seconds) and sent them to the second client. The second client then sent 100 frames back and the app played them. No Android crashes were logged.
- Blocking hides both users from search and contacts, removes friendship and recent history, ends an active call, and blocks PTT. You can block a user from search results (red X button next to Add friend), from a recent chat in the right panel, or from Friends. The red X turns into a green check (Unblock) in the same place, and you can also unblock on the Blocked page.
- Profile shows name, username, email with confirmed status, phone (with an edit field and **SAVE PHONE NUMBER**), and password as hidden. Email change and password change call the right backend endpoints.
- Password changes end old live connections and old session tokens. Login retries are rate-limited. Google sign-in does not let an unconfirmed password sign-up take over an account.

Automated backend tests:

```
cd backend
npm install
npm test
```

The 25 tests cover validation, unique username/email, confirmation tokens (including the link page that only confirms after a button press), search, friends, presence events, audio relay, half-duplex denial, busy and offline cases, blocking, profile changes, live-session shutdown on password change, Google sign-in with a mocked verifier (new user, unconfirmed account claim, and verified account link), login throttling, production email gating, async error handling, groups (create, friends-only members, group audio to every online member, half duplex in groups, owner-only edit and delete), open rooms (create by name, join by the same name, room audio, non-member denial, and room removal when the last member leaves), and status plus phone updates (Available/Busy presence broadcast, busy refusal for direct calls, busy members skipped in group and room calls, phone add/change/search, and `status` in peer lists).

## What is not done or not verified yet

- **Backend deployment, live email delivery, and real Google Sign-In are not done.** They need Scott's Render/Google/email accounts. The Google endpoint and email message paths are tested with mocks/captured messages, not live provider calls.
- **No physical-phone test.** The Android app was run on an Android 11 emulator; the second phone was a Node WebSocket client. Real phone speakers, microphones, mobile networks, and echo have not been tried.
- **Background, lock screen, and floating button are not tested on a phone yet.** They compile, and the server side of status and busy calls is tested. Keeping the connection alive depends on the phone's battery setting, the notification permission, and the floating-button permission. The listening service starts only while the app is open (Android does not allow a microphone service to start from the background), and it does not restart by itself after a phone reboot.
- **No text chat.** "Chat" selects a person for push-to-talk; it does not open a text conversation. Recent is recorded when a PTT call starts.
- **No forgot-password flow, account deletion, call history, or admin tools.**
- **Audio is raw 16 kHz PCM**, about 32 KB/s while someone talks. No Opus compression, noise suppression, or echo cancellation.
- **Single SQLite server.** Fine for two phones, not designed for large scale. Login and sign-up limits are kept in server memory, so they reset on restart and do not coordinate across multiple servers. The app stores its session token in normal app preferences, not encrypted storage; Android backup is disabled for the app.
- **Debug APK**, not a release/Play Store build. The default server address baked into it is the emulator address `http://10.0.2.2:8080`, so enter your deployed URL in **Server settings**. The debug build permits plain `http://` only for local or private network addresses; release builds require HTTPS.
- No phone-call interruption, Bluetooth/headset button, weekly schedule, custom receive volume, or sound and haptics settings.

## Build the Android app yourself

Requirements: JDK 17, Android SDK Platform 35, Build-Tools 35.0.0, and `ANDROID_HOME` set.

```
cd android
./gradlew assembleDebug
```

The APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`.

To bake a default server URL into a new build:

```
WALKIE_API_BASE_URL=https://your-server.example ./gradlew assembleDebug
```

Users can still override it in **Server settings**.

## Run the backend locally

```
cd backend
npm install
cp .env.example .env   # edit values; email and Google can stay empty
npm start
```

The server listens on `http://localhost:8080` and stores data in `backend/data/walkie.db`. In local development without email keys, the in-app **Confirm email now** button works. In the Android emulator the app's default server address `http://10.0.2.2:8080` reaches this local server. For a physical phone on the same Wi-Fi, use your computer's LAN address in **Server settings**.

`backend/test/peer-sim.mjs` is the manual second-phone simulator used for the emulator test. Run it from `backend/` with `node test/peer-sim.mjs` while the backend is on port 8080. It signs up/logs in `bob_e2e`, waits for `alice_e2e`, logs incoming audio, and replies with a tone.

## Configuration reference

| Variable | Required | Purpose |
| --- | --- | --- |
| `JWT_SECRET` | Yes in production | Signs session and pending Google tokens |
| `DATA_DIR` / `DATABASE_PATH` | No | SQLite location (default `./data` / `$DATA_DIR/walkie.db`) |
| `PORT` | No | HTTP/WebSocket port (default `8080`) |
| `PUBLIC_URL` | Yes in production | Public HTTPS origin used in email links. On Render, `RENDER_EXTERNAL_URL` is used automatically |
| `GOOGLE_CLIENT_ID` | For Google sign-in | Web OAuth client ID; also the app's server client ID |
| `SMTP_HOST`, `SMTP_PORT`, `SMTP_SECURE`, `SMTP_USER`, `SMTP_PASS`, `MAIL_FROM` | For email | SMTP delivery, e.g. Gmail app password |
| `RESEND_API_KEY`, `MAIL_FROM` | For email (alternative) | Resend HTTP API delivery |
| `MAX_PTT_CALL_MS` | No | Safety timeout for a held PTT call (default 10 minutes) |

Never put server secrets in the Android project. The app only needs the server URL and the user's own session token.
