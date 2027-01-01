# Walkie — architecture and data model

## First version

Two parts:

1. **Android app** (`android/`): Kotlin, Jetpack Compose, one Activity. It has
   sign-up, email/password sign-in, Google sign-in, search, friends, recent
   contacts, blocking, profile, and a push-to-talk button. Audio is recorded as
   16 kHz, 16-bit mono PCM and played with Android `AudioRecord` / `AudioTrack`.
2. **Backend** (`backend/`): one Node.js service. It has the REST API, email
   delivery, SQLite storage, user presence, and a WebSocket that relays both
   control messages and live audio.

No audio server key or other secret is stored in the app. The app keeps only
the signed-in user's session token and the server address.

## Why this stack

A single small server gives real accounts, presence, blocking, and live audio
without separate products for auth, database, and TURN. Push-to-talk audio is
sent over the same encrypted WebSocket as the controls (`wss://` in
production). It does not need WebRTC TURN servers. The tradeoff is raw PCM
audio at about 32 KB/s while someone is talking. That is fine for two phones in
this first version.

## Backend HTTP API

All API routes are under `/api`. Errors have the shape
`{"error":{"code":"...","message":"..."}}`. Private routes use
`Authorization: Bearer <session token>`.

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/healthz` | Health check and enabled features |
| GET | `/api/config` | Public Google client ID and email status |
| POST | `/api/auth/signup` | Create account; sends confirmation email |
| POST | `/api/auth/login` | Email and password sign-in |
| POST | `/api/auth/google` | Sign in with a Google ID token |
| POST | `/api/auth/google/complete` | Create a Google account with a username |
| GET | `/api/auth/me` | Fresh profile |
| POST | `/api/auth/resend-verification` | New confirmation email |
| POST | `/api/auth/verify-email` | Confirm a token from the app (used by the local dev fallback) |
| GET | `/verify-email?token=...` | Email link target; shows a confirmation page without changing state |
| POST | `/verify-email` | Confirm the token from the confirmation page button |
| POST | `/api/profile/email` | Request an email change; sends confirmation to new address |
| POST | `/api/profile/password` | Change or set password; sends notice email |
| PUT | `/api/profile/phone` | Add or change the phone number (`phone`); works for Google accounts too |
| GET | `/api/users/search?q=...` | Search username, email, or phone |
| GET | `/api/contacts` | Friends and recent non-friend contacts |
| POST | `/api/friends/:id` | Add a friend |
| DELETE | `/api/friends/:id` | Remove a friend |
| POST | `/api/blocks/:id` | Block a user |
| DELETE | `/api/blocks/:id` | Unblock a user |
| GET | `/api/blocks` | Blocked users |
| GET | `/api/groups` | Groups you belong to, with the other members and their online state |
| POST | `/api/groups` | Create a group (`name`, `memberIds`); only friends can be added |
| PUT | `/api/groups/:id` | Owner renames a group or changes its members |
| DELETE | `/api/groups/:id` | Owner deletes a group |

Search, contacts, friends, blocks, and push-to-talk require a confirmed email.
Blocked relations are hidden in both directions.

Auth rules:

- Session tokens carry the user's `token_version`. A password change bumps it,
  closes all live sockets for that user, and makes old tokens invalid.
- Google sign-in for an existing email links a verified password account. If the
  existing password account was never confirmed, Google claims it instead, removes
  its password, bumps `token_version`, closes live sockets, and voids pending email
  tokens.
- Login, sign-up, Google sign-in, resend, email change, and current-password checks
  have simple in-memory rate limits in the single server process.
- In production, email/password sign-up, resend, and email change return `503`
  until email delivery is configured. The development-only confirmation token is
  never returned when `NODE_ENV=production`.
- `PUBLIC_URL` is required in production and is used to build links in email.
  Opening the link only shows a Confirm button; the POST performs the change.

## WebSocket protocol

Endpoint: `/ws`. The first text frame must be:

```json
{"type":"auth","token":"<session token>"}
```

Control frames are JSON text. Audio frames are binary PCM and are only accepted
from the user who is currently transmitting.

| Type | Direction | Fields |
| --- | --- | --- |
| `auth_ok` | server to client | `user` |
| `presence` | server to client | `userId`, `online`, `status` (`available` or `busy`) |
| `status_set` | client to server | `status`; the server saves it on the user row and rebroadcasts presence to friends, recent contacts, and group co-members |
| `directory_changed` | server to client | none; refresh contacts and search |
| `groups_changed` | server to client | none; refresh groups |
| `room_join` | client to server | `name` (room name; 2 to 40 characters, case does not matter) |
| `room_joined` | server to client | `room` (`key`, `name`, `members`) |
| `room_members` | server to client | `room`; sent to the other members when someone joins or leaves |
| `room_leave` | client to server | none |
| `room_left` | server to client | `key` |
| `room_error` | server to client | `message` |
| `room_ptt_start` | client to server | `key` (room key from `room_joined`) |
| `ptt_start` | client to server | `to` (user id) |
| `group_ptt_start` | client to server | `groupId` |
| `ptt_started` | server to client | `callId`, `to`, `peer`; for a group: `callId`, `groupId`, `group`, `recipients`; for a room: `callId`, `roomKey`, `room`, `recipients` |
| `incoming_ptt` | server to client | `callId`, `from`; for a group also `group`; for a room also `room` |
| `ptt_denied` | server to client | `reason`, `message`, optional `to`, `groupId`, or `roomKey` |
| `ptt_stop` | client to server | `callId` |
| `ptt_ended` | server to client | `callId`, `reason`, optional `peerId`, and `groupId` or `roomKey` for a group or room |
| `ping` / `pong` | both | none |

Audio format: 16 kHz, mono, signed 16-bit little-endian PCM, 640-byte frames
(20 ms). The server forwards each frame from the transmitter to every socket
of the receiver. Larger binary frames are dropped. A per-call token bucket allows
50 frames per second with a burst for slow networks, and audio is skipped for a
receiver whose socket buffer is already large.

Half duplex is enforced on the server per user: a user can have one call role
at a time. A receiver cannot start a call until the sender releases. A busy
target rejects the start. A block or disconnect ends an active call.

Open rooms are kept in server memory only. A user is in one room at a time. The
first join for a room name starts the room; later joins with the same name (case
and extra spaces ignored) join it. Leaving the room, switching rooms, or closing
the last WebSocket removes the user. When the last member leaves, the room is
deleted. A room call works like a group call, but the recipients are the other
room members. Room membership ends when the app disconnects.

Group calls use the same audio path. `group_ptt_start` sends the frame to every
online, reachable member who is not in another call. Offline or busy members
are skipped. A member who is listening cannot transmit until the sender
releases. If every member is offline, busy, or blocked, the start is denied
with `offline`, `busy`, `empty`, or `unavailable`. A blocked pair does not
hear each other in a group call.

## Data model (SQLite)

- `users`: `id` (UUID text), `name`, `email`, `email_lower` (unique), `phone`,
  `phone_norm`, `username`, `username_lower` (unique), `password_hash`
  (scrypt, nullable for Google-only accounts), `google_sub` (unique, nullable),
  `email_verified`, `token_version`, `created_at`.
- `email_tokens`: `id`, `user_id`, `kind` (`verify` or `change_email`),
  `new_email`, `token_hash`, `expires_at`, `used_at`, `created_at`. Raw tokens
  are never stored.
- `friendships`: `user_id`, `friend_id`, `created_at`; two rows per friendship.
- `blocks`: `blocker_id`, `blocked_id`, `created_at`.
- `recent_contacts`: `owner_id`, `other_id`, `last_at`; written when a PTT call
  starts. The contacts query hides rows that are now friends or blocked.
- `groups`: `id`, `name`, `owner_id`, `created_at`.
- `group_members`: `group_id`, `user_id`, `created_at`; one row per member. The
  owner is always a member. Only the owner can rename, edit members, or delete.
- Presence is in memory, keyed by authenticated WebSocket connections. It is
  accurate while the app process is connected.

## Configuration and secrets

Backend environment variables:

- `JWT_SECRET` and `PUBLIC_URL` (both required in production; Render sets
  `RENDER_EXTERNAL_URL`), `PORT`, `DATA_DIR`, `DATABASE_PATH`.
- `GOOGLE_CLIENT_ID` (web client ID; also the server client ID in the app).
- Email: either `RESEND_API_KEY` + `MAIL_FROM`, or `SMTP_HOST`, `SMTP_PORT`,
  `SMTP_SECURE`, `SMTP_USER`, `SMTP_PASS`, `MAIL_FROM`. Email is required for
  email/password sign-up in production; local development can use the in-app
  confirmation fallback instead.

See `README.md` for exactly where to get each value and how to deploy.
