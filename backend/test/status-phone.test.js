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

function makeHarness() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'walkie-status-test-'));
  const config = loadConfig({
    NODE_ENV: 'test',
    JWT_SECRET: 'test-secret-for-walkie',
    DATA_DIR: dir,
    PUBLIC_URL: 'https://walkie.test',
    GOOGLE_CLIENT_ID: '',
    MAIL_FROM: '',
  });
  const db = openDatabase(config.dbPath);
  const fakeMailer = { configured: false, async send() { return { sent: false, reason: 'not_configured' }; } };
  const logger = { log() {}, error() {} };
  const { app, realtime } = createWalkieApp({ config, db, mailer: fakeMailer, logger });
  const server = http.createServer(app);
  realtime.attach(server);
  return {
    db,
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

async function makeUser(base, { name, email, phone, username }) {
  const signup = await call(base, 'POST', '/api/auth/signup', {
    body: { name, email, phone, username, password: 'password123', confirmPassword: 'password123' },
  });
  assert.equal(signup.status, 201, JSON.stringify(signup.body));
  const verify = await call(base, 'POST', '/api/auth/verify-email', {
    body: { token: signup.body.devVerificationToken },
  });
  assert.equal(verify.status, 200);
  return { token: signup.body.token, user: verify.body.user };
}

function connectSocket(wsBase, token) {
  const ws = new WebSocket(`${wsBase}/ws`);
  const queue = [];
  const waiters = [];
  ws.on('message', (data, isBinary) => {
    const item = isBinary ? { binary: true, data: Buffer.from(data) } : { binary: false, ...JSON.parse(data.toString()) };
    const index = waiters.findIndex((waiter) => waiter.predicate(item));
    if (index >= 0) {
      const [waiter] = waiters.splice(index, 1);
      clearTimeout(waiter.timer);
      waiter.resolve(item);
    } else {
      queue.push(item);
    }
  });
  const opened = new Promise((resolve, reject) => {
    ws.once('open', resolve);
    ws.once('error', reject);
  });
  return {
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
    async close() {
      await new Promise((resolve) => {
        ws.once('close', resolve);
        ws.close();
      });
    },
  };
}

test('Walkie backend: status available/busy and phone profile updates', async (t) => {
  const h = makeHarness();
  const { base, wsBase } = await h.listen();
  const sockets = [];
  try {
    const alice = await makeUser(base, { name: 'Alice Radio', email: 'alice@example.com', phone: '+1 555 010 0001', username: 'alice_radio' });
    const bob = await makeUser(base, { name: 'Bob Base', email: 'bob@example.com', phone: '+1 555 010 0002', username: 'bob_radio' });
    const carol = await makeUser(base, { name: 'Carol Mobile', email: 'carol@example.com', phone: '+1 555 010 0003', username: 'carol_radio' });
    const dave = await makeUser(base, { name: 'Dave Stranger', email: 'dave@example.com', phone: '+1 555 010 0004', username: 'dave_radio' });
    for (const friend of [bob, carol]) {
      assert.equal((await call(base, 'POST', `/api/friends/${friend.user.id}`, { token: alice.token })).status, 200);
    }
    assert.equal((await call(base, 'POST', `/api/friends/${bob.user.id}`, { token: alice.token })).status, 200);
    const createdGroup = await call(base, 'POST', '/api/groups', {
      token: alice.token,
      body: { name: 'Crew', memberIds: [bob.user.id, carol.user.id] },
    });
    assert.equal(createdGroup.status, 201, JSON.stringify(createdGroup.body));
    const group = createdGroup.body.group;

    await t.test('status_set busy broadcasts presence with the new status to friends', async () => {
      const A = connectSocket(wsBase, alice.token);
      const B = connectSocket(wsBase, bob.token);
      sockets.push(A, B);
      await A.auth();
      await B.auth();
      const online = await A.next((m) => m.type === 'presence' && m.userId === bob.user.id && m.online === true);
      assert.equal(online.status, 'available');

      B.sendJson({ type: 'status_set', status: 'busy' });
      const busy = await A.next((m) => m.type === 'presence' && m.userId === bob.user.id && m.status === 'busy');
      assert.equal(busy.online, true);

      B.sendJson({ type: 'status_set', status: 'available' });
      const back = await A.next((m) => m.type === 'presence' && m.userId === bob.user.id && m.status === 'available');
      assert.equal(back.online, true);
    });

    await t.test('a direct call to a busy user is denied, and works once they are available', async () => {
      const A = connectSocket(wsBase, alice.token);
      const B = connectSocket(wsBase, bob.token);
      sockets.push(A, B);
      await A.auth();
      await B.auth();

      B.sendJson({ type: 'status_set', status: 'busy' });
      await A.next((m) => m.type === 'presence' && m.userId === bob.user.id && m.status === 'busy');

      A.sendJson({ type: 'ptt_start', to: bob.user.id });
      const denied = await A.next((m) => m.type === 'ptt_denied');
      assert.equal(denied.reason, 'busy');
      assert.equal(denied.to, bob.user.id);
      assert.match(denied.message, /busy/i);
      assert.equal(await B.next((m) => m.type === 'incoming_ptt', 150).catch(() => null), null);

      B.sendJson({ type: 'status_set', status: 'available' });
      await A.next((m) => m.type === 'presence' && m.userId === bob.user.id && m.status === 'available');
      A.sendJson({ type: 'ptt_start', to: bob.user.id });
      const started = await A.next((m) => m.type === 'ptt_started');
      const incoming = await B.next((m) => m.type === 'incoming_ptt' && m.callId === started.callId);
      assert.equal(incoming.from.id, alice.user.id);
      A.sendJson({ type: 'ptt_stop', callId: started.callId });
      await A.next((m) => m.type === 'ptt_ended' && m.callId === started.callId);
      await B.next((m) => m.type === 'ptt_ended' && m.callId === started.callId);
    });

    await t.test('a group call skips a busy member and still reaches the available one', async () => {
      const A = connectSocket(wsBase, alice.token);
      const B = connectSocket(wsBase, bob.token);
      const C = connectSocket(wsBase, carol.token);
      sockets.push(A, B, C);
      await A.auth();
      await B.auth();
      await C.auth();

      B.sendJson({ type: 'status_set', status: 'busy' });
      await A.next((m) => m.type === 'presence' && m.userId === bob.user.id && m.status === 'busy');

      A.sendJson({ type: 'group_ptt_start', groupId: group.id });
      const started = await A.next((m) => m.type === 'ptt_started');
      assert.equal(started.groupId, group.id);
      const incomingC = await C.next((m) => m.type === 'incoming_ptt' && m.callId === started.callId);
      assert.equal(incomingC.from.id, alice.user.id);
      assert.equal(await B.next((m) => m.type === 'incoming_ptt', 150).catch(() => null), null);
      A.sendJson({ type: 'ptt_stop', callId: started.callId });
      await A.next((m) => m.type === 'ptt_ended' && m.callId === started.callId);
      await C.next((m) => m.type === 'ptt_ended' && m.callId === started.callId);

      // When every other member is busy, the group call is denied as busy.
      C.sendJson({ type: 'status_set', status: 'busy' });
      await A.next((m) => m.type === 'presence' && m.userId === carol.user.id && m.status === 'busy');
      A.sendJson({ type: 'group_ptt_start', groupId: group.id });
      const denied = await A.next((m) => m.type === 'ptt_denied');
      assert.equal(denied.reason, 'busy');
      assert.equal(denied.groupId, group.id);
    });

    await t.test('rooms report member status and skip busy members', async () => {
      const A = connectSocket(wsBase, alice.token);
      const B = connectSocket(wsBase, bob.token);
      sockets.push(A, B);
      await A.auth();
      await B.auth();
      B.sendJson({ type: 'status_set', status: 'busy' });
      await A.next((m) => m.type === 'presence' && m.userId === bob.user.id && m.status === 'busy');

      A.sendJson({ type: 'room_join', name: 'Status Room' });
      await A.next((m) => m.type === 'room_joined');
      B.sendJson({ type: 'room_join', name: 'status room' });
      await B.next((m) => m.type === 'room_joined');
      const members = await A.next((m) => m.type === 'room_members' && m.room.members.length === 2);
      assert.equal(members.room.members.find((m) => m.id === bob.user.id).status, 'busy');
      assert.equal(members.room.members.find((m) => m.id === alice.user.id).status, 'available');

      A.sendJson({ type: 'room_ptt_start', key: 'status room' });
      const denied = await A.next((m) => m.type === 'ptt_denied');
      assert.equal(denied.reason, 'busy');
      assert.equal(denied.roomKey, 'status room');
      A.sendJson({ type: 'room_leave' });
      await A.next((m) => m.type === 'room_left');
      B.sendJson({ type: 'room_leave' });
      await B.next((m) => m.type === 'room_left');
    });

    await t.test('a signed-in account can add, change, and search by phone number', async () => {
      // No password is asked for the phone change, so it works the same for a Google sign-in account.
      const signup = await call(base, 'POST', '/api/auth/signup', {
        body: {
          name: 'Erin Phone',
          email: 'erin@example.com',
          phone: '+1 555 010 0098',
          username: 'erin_phone',
          password: 'password123',
          confirmPassword: 'password123',
        },
      });
      assert.equal(signup.status, 201, JSON.stringify(signup.body));
      const token = signup.body.token;
      // Like a Google account that arrived without a phone number.
      h.db.prepare("UPDATE users SET phone = '', phone_norm = '' WHERE id = ?").run(signup.body.user.id);

      const added = await call(base, 'PUT', '/api/profile/phone', {
        token,
        body: { phone: '+1 555 010 0099' },
      });
      assert.equal(added.status, 200, JSON.stringify(added.body));
      assert.equal(added.body.user.phone, '+15550100099');
      const me = await call(base, 'GET', '/api/auth/me', { token });
      assert.equal(me.body.user.phone, '+15550100099');

      assert.equal(
        (await call(base, 'POST', '/api/auth/verify-email', { body: { token: signup.body.devVerificationToken } })).status,
        200,
      );
      const foundByPhone = await call(base, 'GET', '/api/users/search?q=5550100099', { token: alice.token });
      assert.equal(foundByPhone.status, 200);
      assert.ok(foundByPhone.body.users.some((u) => u.id === signup.body.user.id));

      const changed = await call(base, 'PUT', '/api/profile/phone', {
        token,
        body: { phone: '+1 555 010 0100' },
      });
      assert.equal(changed.status, 200, JSON.stringify(changed.body));
      assert.equal(changed.body.user.phone, '+15550100100');
      const oldPhone = await call(base, 'GET', '/api/users/search?q=5550100099', { token: alice.token });
      assert.ok(!oldPhone.body.users.some((u) => u.id === signup.body.user.id));
      const newPhone = await call(base, 'GET', '/api/users/search?q=5550100100', { token: alice.token });
      assert.ok(newPhone.body.users.some((u) => u.id === signup.body.user.id));

      const invalid = await call(base, 'PUT', '/api/profile/phone', {
        token,
        body: { phone: 'not a phone' },
      });
      assert.equal(invalid.status, 400);
      assert.equal(invalid.body.error.code, 'INVALID_PHONE');
      const empty = await call(base, 'PUT', '/api/profile/phone', { token, body: { phone: '' } });
      assert.equal(empty.status, 400);
      assert.equal(empty.body.error.code, 'INVALID_PHONE');
      const noAuth = await call(base, 'PUT', '/api/profile/phone', { body: { phone: '+1 555 010 0101' } });
      assert.equal(noAuth.status, 401);
    });

    await t.test('contacts, search, groups, and blocks include peer status', async () => {
      h.db.prepare("UPDATE users SET status = 'available' WHERE id = ?").run(carol.user.id);
      assert.equal((await call(base, 'POST', `/api/blocks/${dave.user.id}`, { token: alice.token })).status, 200);
      const B = connectSocket(wsBase, bob.token);
      sockets.push(B);
      await B.auth();
      B.sendJson({ type: 'status_set', status: 'busy' });
      const contacts = await call(base, 'GET', '/api/contacts', { token: alice.token });
      assert.equal(contacts.status, 200, JSON.stringify(contacts.body));
      const bobFriend = contacts.body.friends.find((f) => f.id === bob.user.id);
      assert.equal(bobFriend.status, 'busy');
      assert.equal(contacts.body.friends.find((f) => f.id === carol.user.id).status, 'available');

      const search = await call(base, 'GET', '/api/users/search?q=bob_radio', { token: alice.token });
      assert.equal(search.body.users[0].status, 'busy');

      const groups = await call(base, 'GET', '/api/groups', { token: alice.token });
      const crew = groups.body.groups.find((g) => g.id === group.id);
      assert.equal(crew.members.find((m) => m.id === bob.user.id).status, 'busy');
      assert.equal(crew.members.find((m) => m.id === carol.user.id).status, 'available');

      const blocks = await call(base, 'GET', '/api/blocks', { token: alice.token });
      assert.equal(blocks.status, 200, JSON.stringify(blocks.body));
      assert.equal(blocks.body.users.find((u) => u.id === dave.user.id).status, 'available');
    });
  } finally {
    for (const socket of sockets) {
      try {
        await socket.close();
      } catch {
        // ignore
      }
    }
    await h.close();
  }
});
