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
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'walkie-groups-test-'));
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
    sendBinary(buffer) {
      ws.send(buffer, { binary: true });
    },
    async close() {
      await new Promise((resolve) => {
        ws.once('close', resolve);
        ws.close();
      });
    },
  };
}

test('Walkie backend: groups, membership rules, and group push-to-talk', async (t) => {
  const h = makeHarness();
  const { base, wsBase } = await h.listen();
  const sockets = [];
  try {
    const alice = await makeUser(base, { name: 'Alice Radio', email: 'alice@example.com', phone: '+1 555 010 0001', username: 'alice_radio' });
    const bob = await makeUser(base, { name: 'Bob Base', email: 'bob@example.com', phone: '+1 555 010 0002', username: 'bob_radio' });
    const carol = await makeUser(base, { name: 'Carol Mobile', email: 'carol@example.com', phone: '+1 555 010 0003', username: 'carol_radio' });
    const dave = await makeUser(base, { name: 'Dave Stranger', email: 'dave@example.com', phone: '+1 555 010 0004', username: 'dave_radio' });
    assert.equal((await call(base, 'POST', `/api/friends/${bob.user.id}`, { token: alice.token })).status, 200);
    assert.equal((await call(base, 'POST', `/api/friends/${carol.user.id}`, { token: alice.token })).status, 200);

    let group;

    await t.test('group creation validates the name and only allows friends', async () => {
      const noName = await call(base, 'POST', '/api/groups', {
        token: alice.token,
        body: { name: '   ', memberIds: [bob.user.id] },
      });
      assert.equal(noName.status, 400);

      const stranger = await call(base, 'POST', '/api/groups', {
        token: alice.token,
        body: { name: 'Crew', memberIds: [bob.user.id, dave.user.id] },
      });
      assert.equal(stranger.status, 400);
      assert.equal(stranger.body.error.code, 'INVALID_GROUP');

      const created = await call(base, 'POST', '/api/groups', {
        token: alice.token,
        body: { name: '  Work   Crew ', memberIds: [bob.user.id, carol.user.id] },
      });
      assert.equal(created.status, 201, JSON.stringify(created.body));
      group = created.body.group;
      assert.equal(group.name, 'Work Crew');
      assert.equal(group.isOwner, true);
      assert.deepEqual(group.members.map((m) => m.username).sort(), ['bob_radio', 'carol_radio']);

      const bobGroups = await call(base, 'GET', '/api/groups', { token: bob.token });
      assert.equal(bobGroups.status, 200);
      assert.equal(bobGroups.body.groups.length, 1);
      assert.equal(bobGroups.body.groups[0].isOwner, false);
      assert.deepEqual(bobGroups.body.groups[0].members.map((m) => m.username), ['alice_radio', 'carol_radio']);
      const daveGroups = await call(base, 'GET', '/api/groups', { token: dave.token });
      assert.equal(daveGroups.body.groups.length, 0);
    });

    await t.test('group push-to-talk reaches online members and keeps half duplex', async () => {
      const A = connectSocket(wsBase, alice.token);
      const B = connectSocket(wsBase, bob.token);
      const C = connectSocket(wsBase, carol.token);
      sockets.push(A, B, C);
      await A.auth();
      await B.auth();
      await C.auth();

      A.sendJson({ type: 'group_ptt_start', groupId: group.id });
      const started = await A.next((m) => m.type === 'ptt_started');
      assert.equal(started.groupId, group.id);
      assert.equal(started.to, '');
      const incomingB = await B.next((m) => m.type === 'incoming_ptt' && m.callId === started.callId);
      const incomingC = await C.next((m) => m.type === 'incoming_ptt' && m.callId === started.callId);
      assert.equal(incomingB.from.id, alice.user.id);
      assert.equal(incomingB.group.id, group.id);
      assert.equal(incomingB.group.name, 'Work Crew');
      assert.equal(incomingC.group.id, group.id);

      const frame = Buffer.alloc(640, 7);
      A.sendBinary(frame);
      assert.deepEqual((await B.next((m) => m.binary === true)).data, frame);
      assert.deepEqual((await C.next((m) => m.binary === true)).data, frame);

      // Bob is listening, so he cannot start a group or a 1:1 call.
      B.sendJson({ type: 'group_ptt_start', groupId: group.id });
      const denied = await B.next((m) => m.type === 'ptt_denied');
      assert.equal(denied.reason, 'receiving');
      assert.equal(denied.groupId, group.id);

      A.sendJson({ type: 'ptt_stop', callId: started.callId });
      await A.next((m) => m.type === 'ptt_ended' && m.callId === started.callId);
      await B.next((m) => m.type === 'ptt_ended' && m.callId === started.callId);
      await C.next((m) => m.type === 'ptt_ended' && m.callId === started.callId);

      // Carol can reply to the whole group.
      C.sendJson({ type: 'group_ptt_start', groupId: group.id });
      const reply = await C.next((m) => m.type === 'ptt_started');
      await A.next((m) => m.type === 'incoming_ptt' && m.callId === reply.callId);
      await B.next((m) => m.type === 'incoming_ptt' && m.callId === reply.callId);
      const replyFrame = Buffer.alloc(640, 9);
      C.sendBinary(replyFrame);
      assert.deepEqual((await A.next((m) => m.binary === true)).data, replyFrame);
      assert.deepEqual((await B.next((m) => m.binary === true)).data, replyFrame);
      C.sendJson({ type: 'ptt_stop', callId: reply.callId });
      await A.next((m) => m.type === 'ptt_ended' && m.callId === reply.callId);
      await B.next((m) => m.type === 'ptt_ended' && m.callId === reply.callId);

      // A non-member cannot start a group call.
      D_setup: {
        const D = connectSocket(wsBase, dave.token);
        sockets.push(D);
        await D.auth();
        D.sendJson({ type: 'group_ptt_start', groupId: group.id });
        const notMember = await D.next((m) => m.type === 'ptt_denied');
        assert.equal(notMember.reason, 'unavailable');
        await D.close();
        sockets.pop();
      }

      // When every listener leaves, the group is reported offline.
      await B.close();
      await C.close();
      sockets.splice(sockets.indexOf(B), 1);
      sockets.splice(sockets.indexOf(C), 1);
      A.sendJson({ type: 'group_ptt_start', groupId: group.id });
      const offline = await A.next((m) => m.type === 'ptt_denied');
      assert.equal(offline.reason, 'offline');
      assert.equal(offline.groupId, group.id);
    });

    await t.test('only the owner can rename, edit members, or delete a group', async () => {
      const bobGroups = await call(base, 'GET', '/api/groups', { token: bob.token });
      assert.equal(bobGroups.body.groups.length, 1);
      const bobView = bobGroups.body.groups[0];
      assert.ok(bobView.members.some((m) => m.username === 'alice_radio'));

      const notOwner = await call(base, 'PUT', `/api/groups/${group.id}`, {
        token: bob.token,
        body: { name: 'Hijack', memberIds: [alice.user.id] },
      });
      assert.equal(notOwner.status, 403);

      const bobDelete = await call(base, 'DELETE', `/api/groups/${group.id}`, { token: bob.token });
      assert.equal(bobDelete.status, 403);

      const edited = await call(base, 'PUT', `/api/groups/${group.id}`, {
        token: alice.token,
        body: { name: 'Day Shift', memberIds: [bob.user.id] },
      });
      assert.equal(edited.status, 200, JSON.stringify(edited.body));
      assert.equal(edited.body.group.name, 'Day Shift');
      assert.deepEqual(edited.body.group.members.map((m) => m.username), ['bob_radio']);

      const carolGroups = await call(base, 'GET', '/api/groups', { token: carol.token });
      assert.equal(carolGroups.body.groups.length, 0);

      const deleted = await call(base, 'DELETE', `/api/groups/${group.id}`, { token: alice.token });
      assert.equal(deleted.status, 200);
      const afterDelete = await call(base, 'GET', '/api/groups', { token: bob.token });
      assert.equal(afterDelete.body.groups.length, 0);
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

test('Walkie backend: open rooms come and go with their members', async (t) => {
  const h = makeHarness();
  const { base, wsBase } = await h.listen();
  const sockets = [];
  try {
    const alice = await makeUser(base, { name: 'Alice Radio', email: 'alice@example.com', phone: '+1 555 010 0001', username: 'alice_radio' });
    const bob = await makeUser(base, { name: 'Bob Base', email: 'bob@example.com', phone: '+1 555 010 0002', username: 'bob_radio' });
    const A = connectSocket(wsBase, alice.token);
    const B = connectSocket(wsBase, bob.token);
    sockets.push(A, B);
    await A.auth();
    await B.auth();

    await t.test('first user creates the room, second user joins by name', async () => {
      B.sendJson({ type: 'room_join', name: '  Night   Shift ' });
      const joinedB = await B.next((m) => m.type === 'room_joined');
      assert.equal(joinedB.room.name, 'Night Shift');
      assert.equal(joinedB.room.key, 'night shift');
      assert.deepEqual(joinedB.room.members.map((m) => m.username), ['bob_radio']);

      A.sendJson({ type: 'room_join', name: 'night shift' });
      const joinedA = await A.next((m) => m.type === 'room_joined');
      assert.equal(joinedA.room.name, 'Night Shift');
      assert.equal(joinedA.room.members.length, 2);
      const forBob = await B.next((m) => m.type === 'room_members' && m.room.members.length === 2);
      assert.deepEqual(forBob.room.members.map((m) => m.username).sort(), ['alice_radio', 'bob_radio']);

      A.sendJson({ type: 'room_join', name: 'x' });
      const badName = await A.next((m) => m.type === 'room_error');
      assert.match(badName.message, /2 to 40/);
      assert.equal((await A.next((m) => m.type === 'room_error' || false, 100).catch(() => null)), null);
    });

    await t.test('room push-to-talk reaches the other members', async () => {
      A.sendJson({ type: 'room_ptt_start', key: 'night shift' });
      const started = await A.next((m) => m.type === 'ptt_started');
      assert.equal(started.roomKey, 'night shift');
      assert.equal(started.room.name, 'Night Shift');
      const incoming = await B.next((m) => m.type === 'incoming_ptt' && m.callId === started.callId);
      assert.equal(incoming.from.id, alice.user.id);
      assert.equal(incoming.room.key, 'night shift');
      const frame = Buffer.alloc(640, 5);
      A.sendBinary(frame);
      assert.deepEqual((await B.next((m) => m.binary === true)).data, frame);
      A.sendJson({ type: 'ptt_stop', callId: started.callId });
      await A.next((m) => m.type === 'ptt_ended' && m.callId === started.callId);
      await B.next((m) => m.type === 'ptt_ended' && m.callId === started.callId);

      // A user who is not in the room cannot talk to it.
      const C = connectSocket(wsBase, (await makeUser(base, { name: 'Carol Mobile', email: 'carol@example.com', phone: '+1 555 010 0003', username: 'carol_radio' })).token);
      sockets.push(C);
      await C.auth();
      C.sendJson({ type: 'room_ptt_start', key: 'night shift' });
      const denied = await C.next((m) => m.type === 'ptt_denied');
      assert.equal(denied.reason, 'unavailable');
      await C.close();
      sockets.pop();
    });

    await t.test('room closes when the last member leaves', async () => {
      B.sendJson({ type: 'room_leave' });
      await B.next((m) => m.type === 'room_left');
      const afterBob = await A.next((m) => m.type === 'room_members' && m.room.members.length === 1);
      assert.deepEqual(afterBob.room.members.map((m) => m.username), ['alice_radio']);

      // Alone in the room: no one to talk to.
      A.sendJson({ type: 'room_ptt_start', key: 'night shift' });
      const alone = await A.next((m) => m.type === 'ptt_denied');
      assert.equal(alone.reason, 'empty');

      // Last member leaves: the room is gone. A new join starts fresh.
      A.sendJson({ type: 'room_leave' });
      await A.next((m) => m.type === 'room_left');
      B.sendJson({ type: 'room_join', name: 'night shift' });
      const fresh = await B.next((m) => m.type === 'room_joined');
      assert.deepEqual(fresh.room.members.map((m) => m.username), ['bob_radio']);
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
