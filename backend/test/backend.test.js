import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { WebSocket } from 'ws';
import { loadConfig } from '../src/config.js';
import { openDatabase } from '../src/db.js';
import { createWalkieApp } from '../src/app.js';

function makeHarness(googleVerifier = null, envOverrides = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'walkie-test-'));
  const config = loadConfig({
    NODE_ENV: 'test',
    JWT_SECRET: 'test-secret-for-walkie',
    DATA_DIR: dir,
    PUBLIC_URL: 'https://walkie.test',
    GOOGLE_CLIENT_ID: googleVerifier ? 'test-web-client' : '',
    MAIL_FROM: '',
    ...envOverrides,
  });
  const db = openDatabase(config.dbPath);
  const sent = [];
  const fakeMailer = {
    configured: false,
    failNext: false,
    async send(message) {
      if (this.failNext) {
        this.failNext = false;
        throw new Error('simulated mail failure');
      }
      sent.push(message);
      return { sent: false, reason: 'not_configured' };
    },
  };
  const logger = { log() {}, error() {} };
  const { app, realtime } = createWalkieApp({ config, db, mailer: fakeMailer, googleVerifier, logger });
  const server = http.createServer(app);
  realtime.attach(server);
  return {
    dir,
    config,
    db,
    sent,
    fakeMailer,
    realtime,
    async listen() {
      await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
      const { port } = server.address();
      return { port, base: `http://127.0.0.1:${port}`, wsBase: `ws://127.0.0.1:${port}` };
    },
    async close() {
      realtime.close();
      await new Promise((resolve) => server.close(resolve));
      try {
        db.close();
      } catch {
        // ignore
      }
      fs.rmSync(dir, { recursive: true, force: true });
    },
  };
}

async function call(base, method, route, { token, body } = {}) {
  const response = await fetch(base + route, {
    method,
    headers: {
      ...(body ? { 'Content-Type': 'application/json' } : {}),
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await response.text();
  let json = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch {
    json = null;
  }
  return { status: response.status, body: json, text };
}

function connectSocket(wsBase, token) {
  const ws = new WebSocket(`${wsBase}/ws`);
  const queue = [];
  const waiters = [];
  let closed = false;
  let resolveClosed;
  const closedPromise = new Promise((resolve) => {
    resolveClosed = resolve;
  });

  ws.on('message', (data, isBinary) => {
    const item = isBinary
      ? { binary: true, data: Buffer.from(data) }
      : { binary: false, ...JSON.parse(data.toString()) };
    const index = waiters.findIndex((waiter) => waiter.predicate(item));
    if (index >= 0) {
      const [waiter] = waiters.splice(index, 1);
      clearTimeout(waiter.timer);
      waiter.resolve(item);
    } else {
      queue.push(item);
    }
  });
  ws.on('close', (code, reason) => {
    closed = true;
    resolveClosed({ code, reason: String(reason) });
  });

  const opened = new Promise((resolve, reject) => {
    ws.once('open', resolve);
    ws.once('error', reject);
  });

  return {
    ws,
    closed: closedPromise,
    async next(predicate, timeoutMs = 2500) {
      const index = queue.findIndex(predicate);
      if (index >= 0) return queue.splice(index, 1)[0];
      return new Promise((resolve, reject) => {
        const waiter = { predicate, resolve, timer: null };
        waiter.timer = setTimeout(() => {
          const at = waiters.indexOf(waiter);
          if (at >= 0) waiters.splice(at, 1);
          reject(new Error(`Timed out waiting for WebSocket message (${predicate}). Queue: ${JSON.stringify(queue.map((q) => (q.binary ? 'binary' : q.type)))}`));
        }, timeoutMs);
        waiters.push(waiter);
      });
    },
    async auth() {
      await opened;
      ws.send(JSON.stringify({ type: 'auth', token }));
      const message = await this.next((m) => m.type === 'auth_ok' || m.type === 'auth_error');
      assert.equal(message.type, 'auth_ok');
      return message;
    },
    sendJson(payload) {
      ws.send(JSON.stringify(payload));
    },
    sendBinary(buffer) {
      ws.send(buffer, { binary: true });
    },
    async close() {
      if (closed) return;
      await new Promise((resolve) => {
        ws.once('close', resolve);
        ws.close();
      });
    },
  };
}

async function makeUser(base, { name, email, phone, username, password = 'password123' }) {
  const signup = await call(base, 'POST', '/api/auth/signup', {
    body: { name, email, phone, username, password, confirmPassword: password },
  });
  assert.equal(signup.status, 201, JSON.stringify(signup.body));
  const verify = await call(base, 'POST', '/api/auth/verify-email', {
    body: { token: signup.body.devVerificationToken },
  });
  assert.equal(verify.status, 200);
  return { token: signup.body.token, user: verify.body.user, password, signup: signup.body };
}

test('Walkie backend: accounts, directory, blocking, profile, and push-to-talk', async (t) => {
  const h = makeHarness();
  const { base, wsBase } = await h.listen();
  const sockets = [];
  try {
    let alice;
    let bob;
    let carol;

    await t.test('sign-up validates fields, enforces unique username and email, and requires confirmation', async () => {
      const missing = await call(base, 'POST', '/api/auth/signup', {
        body: { name: 'A', email: 'bad', phone: '12', username: 'a!', password: 'short', confirmPassword: 'no' },
      });
      assert.equal(missing.status, 400);

      alice = await call(base, 'POST', '/api/auth/signup', {
        body: {
          name: 'Alice Radio',
          email: 'Alice@Example.com',
          phone: '+1 555 010 0001',
          username: 'Alice_1',
          password: 'password123',
          confirmPassword: 'password123',
        },
      });
      assert.equal(alice.status, 201);
      assert.equal(alice.body.user.email, 'alice@example.com');
      assert.equal(alice.body.user.emailVerified, false);
      assert.ok(alice.body.devVerificationToken);
      assert.equal(alice.body.emailSent, false);

      const sameUsername = await call(base, 'POST', '/api/auth/signup', {
        body: {
          name: 'Other',
          email: 'other@example.com',
          phone: '+1 555 010 0002',
          username: 'alice_1',
          password: 'password123',
          confirmPassword: 'password123',
        },
      });
      assert.equal(sameUsername.status, 409);
      assert.equal(sameUsername.body.error.code, 'USERNAME_TAKEN');

      const sameEmail = await call(base, 'POST', '/api/auth/signup', {
        body: {
          name: 'Other',
          email: 'ALICE@example.com',
          phone: '+1 555 010 0002',
          username: 'other_user',
          password: 'password123',
          confirmPassword: 'password123',
        },
      });
      assert.equal(sameEmail.status, 409);
      assert.equal(sameEmail.body.error.code, 'EMAIL_TAKEN');

      const badEmail = await call(base, 'POST', '/api/auth/signup', {
        body: {
          name: 'Bad Email',
          email: '<img/src=x/onerror=alert(1)>@a.co',
          phone: '+1 555 010 0099',
          username: 'bad_email',
          password: 'password123',
          confirmPassword: 'password123',
        },
      });
      assert.equal(badEmail.status, 400);
      assert.equal(badEmail.body.error.code, 'INVALID_EMAIL');

      const beforeVerify = await call(base, 'GET', '/api/users/search?q=bob', { token: alice.body.token });
      assert.equal(beforeVerify.status, 403);
      assert.equal(beforeVerify.body.error.code, 'EMAIL_NOT_VERIFIED');

      const badToken = await call(base, 'POST', '/api/auth/verify-email', { body: { token: 'nope' } });
      assert.equal(badToken.status, 400);

      // Opening the email link only shows a Confirm button. The GET does not consume the token.
      const page = await fetch(`${base}/verify-email?token=${alice.body.devVerificationToken}`);
      assert.equal(page.status, 200);
      const pageHtml = await page.text();
      assert.match(pageHtml, /Confirm your email/);
      assert.match(pageHtml, /action="\/verify-email"/);
      const stillUnverified = await call(base, 'GET', '/api/auth/me', { token: alice.body.token });
      assert.equal(stillUnverified.body.user.emailVerified, false);

      const confirmPage = await fetch(`${base}/verify-email`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: new URLSearchParams({ token: alice.body.devVerificationToken }).toString(),
      });
      assert.equal(confirmPage.status, 200);
      assert.match(await confirmPage.text(), /Email confirmed/);

      const reused = await call(base, 'POST', '/api/auth/verify-email', {
        body: { token: alice.body.devVerificationToken },
      });
      assert.equal(reused.status, 400);

      const login = await call(base, 'POST', '/api/auth/login', {
        body: { email: 'alice@example.com', password: 'password123' },
      });
      assert.equal(login.status, 200);
      assert.equal(login.body.user.emailVerified, true);
      alice = { token: login.body.token, user: login.body.user };

      const wrong = await call(base, 'POST', '/api/auth/login', {
        body: { email: 'alice@example.com', password: 'not-the-password' },
      });
      assert.equal(wrong.status, 401);
    });

    bob = await makeUser(base, {
      name: 'Bob Base',
      email: 'bob@example.com',
      phone: '+1 555 010 0002',
      username: 'bob_radio',
    });
    carol = await makeUser(base, {
      name: 'Carol Mobile',
      email: 'carol@example.com',
      phone: '+1 555 010 0003',
      username: 'carol_radio',
    });

    await t.test('search finds users by username, email, and phone and toggles friends', async () => {
      const byUsername = await call(base, 'GET', '/api/users/search?q=radio', { token: alice.token });
      assert.equal(byUsername.status, 200);
      assert.deepEqual(byUsername.body.users.map((u) => u.username).sort(), ['bob_radio', 'carol_radio']);

      const byEmail = await call(base, 'GET', '/api/users/search?q=bob@example', { token: alice.token });
      assert.deepEqual(byEmail.body.users.map((u) => u.username), ['bob_radio']);

      const byPhone = await call(base, 'GET', '/api/users/search?q=0100003', { token: alice.token });
      assert.deepEqual(byPhone.body.users.map((u) => u.username), ['carol_radio']);

      const self = await call(base, 'GET', '/api/users/search?q=alice', { token: alice.token });
      assert.equal(self.body.users.length, 0);

      const add = await call(base, 'POST', `/api/friends/${bob.user.id}`, { token: alice.token });
      assert.equal(add.status, 200);
      assert.equal(add.body.friend.username, 'bob_radio');

      const bobContacts = await call(base, 'GET', '/api/contacts', { token: bob.token });
      assert.deepEqual(bobContacts.body.friends.map((u) => u.username), ['Alice_1']);

      const searchAfterAdd = await call(base, 'GET', '/api/users/search?q=bob_radio', { token: alice.token });
      assert.equal(searchAfterAdd.body.users[0].isFriend, true);

      const remove = await call(base, 'DELETE', `/api/friends/${bob.user.id}`, { token: alice.token });
      assert.equal(remove.status, 200);
      const contactsAfterRemove = await call(base, 'GET', '/api/contacts', { token: alice.token });
      assert.equal(contactsAfterRemove.body.friends.length, 0);

      const addAgain = await call(base, 'POST', `/api/friends/${bob.user.id}`, { token: alice.token });
      assert.equal(addAgain.status, 200);
    });

    await t.test('presence, live audio relay, half duplex, busy, offline, and release', async () => {
      const wsAlice = connectSocket(wsBase, alice.token);
      const wsBob = connectSocket(wsBase, bob.token);
      const wsCarol = connectSocket(wsBase, carol.token);
      sockets.push(wsAlice, wsBob, wsCarol);
      await wsAlice.auth();
      await wsBob.auth();
      await wsCarol.auth();

      // Presence is sent to a friend when they go offline and come back online.
      await wsAlice.close();
      sockets.splice(sockets.indexOf(wsAlice), 1);
      const offlineEvent = await wsBob.next((m) => m.type === 'presence' && m.userId === alice.user.id && m.online === false);
      assert.equal(offlineEvent.online, false);
      const wsAlice3 = connectSocket(wsBase, alice.token);
      sockets.push(wsAlice3);
      await wsAlice3.auth();
      const onlineAgain = await wsBob.next((m) => m.type === 'presence' && m.userId === alice.user.id && m.online === true);
      assert.equal(onlineAgain.online, true);
      const A = wsAlice3;
      const B = wsBob;
      const C = wsCarol;

      const search = await call(base, 'GET', '/api/users/search?q=bob_radio', { token: alice.token });
      assert.equal(search.body.users[0].online, true);

      // Start a call. Bob receives it immediately.
      A.sendJson({ type: 'ptt_start', to: bob.user.id });
      const started = await A.next((m) => m.type === 'ptt_started');
      assert.equal(started.to, bob.user.id);
      const incoming = await B.next((m) => m.type === 'incoming_ptt');
      assert.equal(incoming.from.id, alice.user.id);
      assert.equal(incoming.callId, started.callId);

      // Audio is forwarded unchanged and in order.
      const frames = [Buffer.alloc(640, 1), Buffer.alloc(640, 2), Buffer.alloc(640, 3)];
      for (const frame of frames) A.sendBinary(frame);
      for (const frame of frames) {
        const received = await B.next((m) => m.binary === true);
        assert.deepEqual(received.data, frame);
      }

      // Bob cannot talk over Alice while receiving.
      B.sendJson({ type: 'ptt_start', to: alice.user.id });
      const denied = await B.next((m) => m.type === 'ptt_denied');
      assert.equal(denied.reason, 'receiving');

      // Bob cannot start a call to someone else while receiving either.
      B.sendJson({ type: 'ptt_start', to: carol.user.id });
      const deniedOther = await B.next((m) => m.type === 'ptt_denied');
      assert.equal(deniedOther.reason, 'receiving');

      // Carol cannot interrupt a busy Bob.
      C.sendJson({ type: 'ptt_start', to: bob.user.id });
      const busy = await C.next((m) => m.type === 'ptt_denied');
      assert.equal(busy.reason, 'busy');

      // A receiver cannot end the call; only the transmitter's release does.
      B.sendJson({ type: 'ptt_stop', callId: started.callId });
      A.sendBinary(Buffer.alloc(640, 4));
      const fourth = await B.next((m) => m.binary === true && m.data[0] === 4);
      assert.equal(fourth.data.length, 640);

      A.sendJson({ type: 'ptt_stop', callId: started.callId });
      await A.next((m) => m.type === 'ptt_ended' && m.callId === started.callId);
      await B.next((m) => m.type === 'ptt_ended' && m.callId === started.callId);

      // Now Bob can reply. Alice hears him.
      B.sendJson({ type: 'ptt_start', to: alice.user.id });
      const reply = await B.next((m) => m.type === 'ptt_started');
      const incomingReply = await A.next((m) => m.type === 'incoming_ptt' && m.callId === reply.callId);
      assert.equal(incomingReply.from.id, bob.user.id);
      const replyFrame = Buffer.alloc(640, 9);
      B.sendBinary(replyFrame);
      const heard = await A.next((m) => m.binary === true);
      assert.deepEqual(heard.data, replyFrame);
      B.sendJson({ type: 'ptt_stop', callId: reply.callId });
      await A.next((m) => m.type === 'ptt_ended' && m.callId === reply.callId);
      await B.next((m) => m.type === 'ptt_ended' && m.callId === reply.callId);

      // Recent contacts holds non-friends. Carol called nobody, so she is not recent.
      const contacts = await call(base, 'GET', '/api/contacts', { token: alice.token });
      assert.deepEqual(contacts.body.friends.map((u) => u.username), ['bob_radio']);
      assert.equal(contacts.body.recent.length, 0);

      // Carol (online, not a friend) starts a call to Alice. Alice gets a recent entry.
      C.sendJson({ type: 'ptt_start', to: alice.user.id });
      const carolStart = await C.next((m) => m.type === 'ptt_started');
      await A.next((m) => m.type === 'incoming_ptt' && m.callId === carolStart.callId);
      C.sendJson({ type: 'ptt_stop', callId: carolStart.callId });
      await A.next((m) => m.type === 'ptt_ended');
      await C.next((m) => m.type === 'ptt_ended');
      const withRecent = await call(base, 'GET', '/api/contacts', { token: alice.token });
      assert.deepEqual(withRecent.body.recent.map((u) => u.username), ['carol_radio']);

      // Carol goes offline. Alice gets "User is offline".
      await C.close();
      sockets.splice(sockets.indexOf(C), 1);
      A.sendJson({ type: 'ptt_start', to: carol.user.id });
      const offline = await A.next((m) => m.type === 'ptt_denied');
      assert.equal(offline.reason, 'offline');
      assert.equal(offline.message, 'User is offline');

      // Bob disconnects while transmitting: Alice gets ptt_ended.
      B.sendJson({ type: 'ptt_start', to: alice.user.id });
      const bobCall = await B.next((m) => m.type === 'ptt_started');
      await A.next((m) => m.type === 'incoming_ptt' && m.callId === bobCall.callId);
      await B.close();
      sockets.splice(sockets.indexOf(B), 1);
      const endedByLeave = await A.next((m) => m.type === 'ptt_ended' && m.callId === bobCall.callId);
      assert.equal(endedByLeave.reason, 'peer_left');
    });

    await t.test('blocking hides both users, removes friendship and recent, and blocks audio', async () => {
      const A = connectSocket(wsBase, alice.token);
      const C = connectSocket(wsBase, carol.token);
      sockets.push(A, C);
      await A.auth();
      await C.auth();

      const block = await call(base, 'POST', `/api/blocks/${carol.user.id}`, { token: alice.token });
      assert.equal(block.status, 200);
      const blockedList = await call(base, 'GET', '/api/blocks', { token: alice.token });
      assert.deepEqual(blockedList.body.users.map((u) => u.username), ['carol_radio']);

      const aliceLooks = await call(base, 'GET', '/api/users/search?q=carol', { token: alice.token });
      assert.equal(aliceLooks.body.users.length, 0);
      const carolLooks = await call(base, 'GET', '/api/users/search?q=alice', { token: carol.token });
      assert.equal(carolLooks.body.users.length, 0);
      const carolContacts = await call(base, 'GET', '/api/contacts', { token: carol.token });
      assert.equal(carolContacts.body.friends.length, 0);
      assert.equal(carolContacts.body.recent.length, 0);
      const aliceContacts = await call(base, 'GET', '/api/contacts', { token: alice.token });
      assert.equal(aliceContacts.body.recent.length, 0);

      C.sendJson({ type: 'ptt_start', to: alice.user.id });
      const denied = await C.next((m) => m.type === 'ptt_denied');
      assert.equal(denied.reason, 'unavailable');

      // Blocking a friend removes the friendship and ends an active call.
      const B = connectSocket(wsBase, bob.token);
      sockets.push(B);
      await B.auth();
      A.sendJson({ type: 'ptt_start', to: bob.user.id });
      const call1 = await A.next((m) => m.type === 'ptt_started');
      await B.next((m) => m.type === 'incoming_ptt');
      await call(base, 'POST', `/api/blocks/${bob.user.id}`, { token: alice.token });
      const ended = await A.next((m) => m.type === 'ptt_ended' && m.callId === call1.callId);
      assert.equal(ended.reason, 'blocked');
      const friends = await call(base, 'GET', '/api/contacts', { token: alice.token });
      assert.equal(friends.body.friends.length, 0);

      const unblock = await call(base, 'DELETE', `/api/blocks/${bob.user.id}`, { token: alice.token });
      assert.equal(unblock.status, 200);
      const afterUnblock = await call(base, 'GET', '/api/blocks', { token: alice.token });
      assert.deepEqual(afterUnblock.body.users.map((u) => u.username), ['carol_radio']);
    });

    await t.test('profile email change requires confirmation and password change rotates the session', async () => {
      const changeEmail = await call(base, 'POST', '/api/profile/email', {
        token: alice.token,
        body: { newEmail: 'alice.new@example.com', password: 'password123' },
      });
      assert.equal(changeEmail.status, 200);
      assert.equal(changeEmail.body.pendingEmail, 'alice.new@example.com');
      assert.ok(changeEmail.body.devVerificationToken);

      const stillOld = await call(base, 'GET', '/api/auth/me', { token: alice.token });
      assert.equal(stillOld.body.user.email, 'alice@example.com');

      const confirm = await call(base, 'POST', '/api/auth/verify-email', {
        body: { token: changeEmail.body.devVerificationToken },
      });
      assert.equal(confirm.status, 200);
      assert.equal(confirm.body.kind, 'change_email');
      const changed = await call(base, 'GET', '/api/auth/me', { token: alice.token });
      assert.equal(changed.body.user.email, 'alice.new@example.com');

      const wrongCurrent = await call(base, 'POST', '/api/profile/password', {
        token: alice.token,
        body: { currentPassword: 'wrong', newPassword: 'newpassword123', confirmPassword: 'newpassword123' },
      });
      assert.equal(wrongCurrent.status, 400);

      // A live socket from the old session must be closed by the password change.
      const oldSocket = connectSocket(wsBase, alice.token);
      sockets.push(oldSocket);
      await oldSocket.auth();

      const changedPassword = await call(base, 'POST', '/api/profile/password', {
        token: alice.token,
        body: { currentPassword: 'password123', newPassword: 'newpassword123', confirmPassword: 'newpassword123' },
      });
      assert.equal(changedPassword.status, 200);
      assert.ok(changedPassword.body.token);
      assert.notEqual(changedPassword.body.token, alice.token);

      const oldClosed = await Promise.race([
        oldSocket.closed,
        new Promise((_, reject) => setTimeout(() => reject(new Error('Old socket stayed open')), 1500)),
      ]);
      assert.equal(oldClosed.code, 4003);

      // The password-change notice was sent to the new confirmed address.
      assert.ok(h.sent.some((mail) => mail.to === 'alice.new@example.com' && /password was changed/i.test(mail.subject)));

      const oldSession = await call(base, 'GET', '/api/auth/me', { token: alice.token });
      assert.equal(oldSession.status, 401);

      const staleWs = connectSocket(wsBase, alice.token);
      sockets.push(staleWs);
      await assert.rejects(() => staleWs.auth(), /auth_error|closed|Timed out/);

      const oldPassword = await call(base, 'POST', '/api/auth/login', {
        body: { email: 'alice.new@example.com', password: 'password123' },
      });
      assert.equal(oldPassword.status, 401);
      const login = await call(base, 'POST', '/api/auth/login', {
        body: { email: 'alice.new@example.com', password: 'newpassword123' },
      });
      assert.equal(login.status, 200);
      alice = { token: login.body.token, user: login.body.user };
    });
  } finally {
    for (const socket of sockets) await socket.close().catch(() => {});
    await h.close();
  }
});

test('Google sign-in creates accounts, claims unconfirmed accounts safely, and links verified accounts', async () => {
  const verifier = async (idToken) => {
    if (idToken === 'new-user') {
      return {
        sub: 'google-sub-1',
        email: 'gina@gmail.com',
        email_verified: true,
        name: 'Gina Google',
        phone_number: '+1 555 019 9999',
      };
    }
    if (idToken === 'unverified-user') {
      return { sub: 'google-sub-2', email: 'existing@example.com', email_verified: true, name: 'Existing Person' };
    }
    if (idToken === 'verified-user') {
      return { sub: 'google-sub-3', email: 'linked@example.com', email_verified: true, name: 'Linked Person' };
    }
    throw new Error('bad token');
  };
  const h = makeHarness(verifier);
  const { base, wsBase } = await h.listen();
  const sockets = [];
  try {
    const config = await call(base, 'GET', '/api/config');
    assert.equal(config.body.googleClientId, 'test-web-client');
    assert.equal(config.body.googleSignInEnabled, true);

    const bad = await call(base, 'POST', '/api/auth/google', { body: { idToken: 'bad' } });
    assert.equal(bad.status, 401);

    const first = await call(base, 'POST', '/api/auth/google', { body: { idToken: 'new-user' } });
    assert.equal(first.status, 200);
    assert.equal(first.body.needsUsername, true);
    assert.equal(first.body.profile.phone, '+15550199999');

    const invalidUsername = await call(base, 'POST', '/api/auth/google/complete', {
      body: { pendingToken: first.body.pendingToken, username: 'x' },
    });
    assert.equal(invalidUsername.status, 400);

    const complete = await call(base, 'POST', '/api/auth/google/complete', {
      body: { pendingToken: first.body.pendingToken, username: 'gina_radio' },
    });
    assert.equal(complete.status, 201);
    assert.equal(complete.body.user.emailVerified, true);
    assert.equal(complete.body.user.hasPassword, false);
    assert.equal(complete.body.user.provider, 'google');
    assert.equal(complete.body.user.phone, '+15550199999');

    const again = await call(base, 'POST', '/api/auth/google', { body: { idToken: 'new-user' } });
    assert.equal(again.status, 200);
    assert.ok(again.body.token);

    // A Google-only account can set a password from profile without a current password.
    const setPassword = await call(base, 'POST', '/api/profile/password', {
      token: again.body.token,
      body: { newPassword: 'googlepass123', confirmPassword: 'googlepass123' },
    });
    assert.equal(setPassword.status, 200);
    assert.equal(setPassword.body.user.hasPassword, true);

    // Someone created an unconfirmed password account with this email. Google proves
    // the real owner owns it, so the account is claimed, and its old password, sessions,
    // live sockets, and confirmation link are all invalidated.
    const signup = await call(base, 'POST', '/api/auth/signup', {
      body: {
        name: 'Squatter Name',
        email: 'existing@example.com',
        phone: '+15550190000',
        username: 'existing_radio',
        password: 'password123',
        confirmPassword: 'password123',
      },
    });
    assert.equal(signup.status, 201);
    const oldSocket = connectSocket(wsBase, signup.body.token);
    sockets.push(oldSocket);
    await oldSocket.auth();

    const claimed = await call(base, 'POST', '/api/auth/google', { body: { idToken: 'unverified-user' } });
    assert.equal(claimed.status, 200);
    assert.equal(claimed.body.user.emailVerified, true);
    assert.equal(claimed.body.user.username, 'existing_radio');
    assert.equal(claimed.body.user.provider, 'google');
    assert.equal(claimed.body.user.hasPassword, false);
    assert.equal(claimed.body.user.name, 'Existing Person');

    const oldClosed = await Promise.race([
      oldSocket.closed,
      new Promise((_, reject) => setTimeout(() => reject(new Error('Old socket stayed open')), 1500)),
    ]);
    assert.equal(oldClosed.code, 4003);

    const oldSession = await call(base, 'GET', '/api/auth/me', { token: signup.body.token });
    assert.equal(oldSession.status, 401);
    const oldPassword = await call(base, 'POST', '/api/auth/login', {
      body: { email: 'existing@example.com', password: 'password123' },
    });
    assert.equal(oldPassword.status, 401);
    const oldVerify = await call(base, 'POST', '/api/auth/verify-email', {
      body: { token: signup.body.devVerificationToken },
    });
    assert.equal(oldVerify.status, 400);

    // A verified password account keeps its password when Google is linked.
    await makeUser(base, {
      name: 'Linked Person',
      email: 'linked@example.com',
      phone: '+15550190001',
      username: 'linked_radio',
    });
    const linked = await call(base, 'POST', '/api/auth/google', { body: { idToken: 'verified-user' } });
    assert.equal(linked.status, 200);
    assert.equal(linked.body.user.emailVerified, true);
    assert.equal(linked.body.user.username, 'linked_radio');
    assert.equal(linked.body.user.provider, 'both');
    const passwordStillWorks = await call(base, 'POST', '/api/auth/login', {
      body: { email: 'linked@example.com', password: 'password123' },
    });
    assert.equal(passwordStillWorks.status, 200);
  } finally {
    for (const socket of sockets) await socket.close().catch(() => {});
    await h.close();
  }
});

test('login throttling blocks brute force before it reaches the password check', async () => {
  const h = makeHarness();
  const { base } = await h.listen();
  try {
    await makeUser(base, {
      name: 'Throttle User',
      email: 'throttle@example.com',
      phone: '+15550190002',
      username: 'throttle_user',
    });
    for (let attempt = 0; attempt < 10; attempt += 1) {
      const wrong = await call(base, 'POST', '/api/auth/login', {
        body: { email: 'throttle@example.com', password: 'wrong-password' },
      });
      assert.equal(wrong.status, 401);
    }
    const blocked = await call(base, 'POST', '/api/auth/login', {
      body: { email: 'throttle@example.com', password: 'password123' },
    });
    assert.equal(blocked.status, 429);
    assert.equal(blocked.body.error.code, 'TOO_MANY_ATTEMPTS');
  } finally {
    await h.close();
  }
});

test('production requires PUBLIC_URL and does not expose dev confirmation tokens', async () => {
  assert.throws(() => loadConfig({ NODE_ENV: 'production', JWT_SECRET: 'test-secret' }), /PUBLIC_URL/);
  const h = makeHarness(null, { NODE_ENV: 'production' });
  const { base } = await h.listen();
  try {
    const signup = await call(base, 'POST', '/api/auth/signup', {
      body: {
        name: 'Prod User',
        email: 'prod@example.com',
        phone: '+15550190003',
        username: 'prod_user',
        password: 'password123',
        confirmPassword: 'password123',
      },
    });
    assert.equal(signup.status, 503);
    assert.equal(signup.body.error.code, 'EMAIL_NOT_CONFIGURED');
    assert.equal(signup.body.devVerificationToken, undefined);
    const health = await call(base, 'GET', '/healthz');
    assert.equal(health.status, 200);
    assert.equal(health.body.emailConfigured, false);
  } finally {
    await h.close();
  }
});

test('an async route error returns JSON 500 and leaves the server running', async () => {
  const h = makeHarness();
  const { base } = await h.listen();
  try {
    h.fakeMailer.failNext = true;
    const signup = await call(base, 'POST', '/api/auth/signup', {
      body: {
        name: 'Error User',
        email: 'mailfail@example.com',
        phone: '+15550190004',
        username: 'mailfail_user',
        password: 'password123',
        confirmPassword: 'password123',
      },
    });
    assert.equal(signup.status, 500);
    assert.equal(signup.body.error.code, 'SERVER_ERROR');
    const health = await call(base, 'GET', '/healthz');
    assert.equal(health.status, 200);
  } finally {
    await h.close();
  }
});
