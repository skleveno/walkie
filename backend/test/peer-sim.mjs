// Manual two-phone simulator for local end-to-end checks.
// Run from the backend folder while the server is on port 8080:
//   node test/peer-sim.mjs
// It creates/logs in Bob, waits for alice_e2e to exist, connects, logs
// incoming audio, then replies with a one-second 440 Hz tone after each call.
import WebSocket from 'ws';
import fs from 'node:fs';

const API = process.env.PEER_API || 'http://127.0.0.1:8080';
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const log = (...args) => console.log(new Date().toISOString().slice(11, 23), ...args);

async function req(method, path, body, token) {
  const res = await fetch(API + path, {
    method,
    headers: {
      ...(body ? { 'Content-Type': 'application/json' } : {}),
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  const json = await res.json().catch(() => ({}));
  if (!res.ok) {
    throw Object.assign(new Error(json?.error?.message || `HTTP ${res.status}`), {
      status: res.status,
      code: json?.error?.code,
    });
  }
  return json;
}

async function ensureBob() {
  const creds = { email: 'bob.e2e@example.com', password: 'password123' };
  try {
    const signup = await req('POST', '/api/auth/signup', {
      name: 'Bob E2E',
      ...creds,
      phone: '15550100002',
      username: 'bob_e2e',
      confirmPassword: creds.password,
    });
    await req('POST', '/api/auth/verify-email', { token: signup.devVerificationToken });
    log('Bob signed up and verified');
  } catch (error) {
    if (error.code !== 'EMAIL_TAKEN' && error.code !== 'USERNAME_TAKEN') log('signup note:', error.message);
  }
  const login = await req('POST', '/api/auth/login', creds);
  if (!login.user.emailVerified) {
    const resent = await req('POST', '/api/auth/resend-verification', {}, login.token);
    if (resent.devVerificationToken) {
      await req('POST', '/api/auth/verify-email', { token: resent.devVerificationToken });
      log('Bob email confirmed');
    } else {
      log('Bob still needs email confirmation; exiting');
      process.exit(1);
    }
  }
  return { token: login.token, user: login.user };
}

const bob = await ensureBob();
log('Bob login ok', bob.user.id, '@' + bob.user.username);

let aliceId = null;
for (let i = 0; i < 120 && !aliceId; i++) {
  try {
    const res = await req('GET', '/api/users/search?q=alice_e2e', null, bob.token);
    const hit = res.users.find((u) => u.username.toLowerCase() === 'alice_e2e');
    if (hit) aliceId = hit.id;
  } catch (error) {
    if (i === 0) log('search note:', error.message);
  }
  if (!aliceId) await sleep(500);
}
if (!aliceId) {
  log('Alice was not found; exiting');
  process.exit(1);
}
log('Alice found', aliceId);
fs.writeFileSync('/tmp/bob-peer-info.json', JSON.stringify({ aliceId, bobId: bob.user.id, bobToken: bob.token }));

const ws = new WebSocket(API.replace(/^http/, 'ws') + '/ws');
let receivingCallId = null;
let pendingReply = false;
let replyCallId = null;
let audioFrames = 0;
let replying = false;

const sendJson = (obj) => ws.send(JSON.stringify(obj));

function makeToneFrame(index) {
  const buf = Buffer.alloc(640);
  const on = Math.floor(index / 12) % 2 === 0;
  for (let i = 0; i < 320; i++) {
    const t = (index * 320 + i) / 16000;
    const sample = on ? Math.round(Math.sin(2 * Math.PI * 440 * t) * 9000) : 0;
    buf.writeInt16LE(sample, i * 2);
  }
  return buf;
}

ws.on('open', () => sendJson({ type: 'auth', token: bob.token }));

ws.on('message', async (data, isBinary) => {
  if (isBinary) {
    audioFrames += 1;
    if (audioFrames === 1) log(`incoming audio started (call ${receivingCallId})`);
    return;
  }
  const msg = JSON.parse(data.toString());
  if (msg.type === 'auth_ok') {
    log('Bob connected and authenticated; READY');
    fs.writeFileSync('/tmp/bob-ready', '1');
    return;
  }
  log('event', JSON.stringify(msg));
  if (msg.type === 'incoming_ptt' && msg.from.id === aliceId) {
    receivingCallId = msg.callId;
    audioFrames = 0;
  }
  if (msg.type === 'ptt_ended' && msg.callId === receivingCallId) {
    log(`Alice stopped; received ${audioFrames} audio frames`);
    receivingCallId = null;
    if (!replying) setTimeout(startReply, 900);
  }
  if (msg.type === 'ptt_started' && pendingReply) {
    pendingReply = false;
    replyCallId = msg.callId;
    for (let i = 0; i < 100; i += 1) {
      if (ws.readyState !== WebSocket.OPEN) break;
      ws.send(makeToneFrame(i), { binary: true });
      await sleep(20);
    }
    sendJson({ type: 'ptt_stop', callId: replyCallId });
    log('Bob sent 100 audio frames (2 seconds of 440 Hz beeps) and released');
  }
});

async function startReply() {
  if (replying || ws.readyState !== WebSocket.OPEN || receivingCallId) return;
  replying = true;
  pendingReply = true;
  log('Bob starts reply to Alice');
  sendJson({ type: 'ptt_start', to: aliceId });
  await sleep(2500);
  if (pendingReply) {
    pendingReply = false;
    replying = false;
    log('Bob reply was not granted');
  }
}

ws.on('close', (code, reason) => {
  log('Bob socket closed', code, reason.toString());
  replying = false;
  pendingReply = false;
});
ws.on('error', (error) => log('socket error', error.message));
