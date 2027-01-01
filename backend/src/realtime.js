import crypto from 'node:crypto';
import { WebSocketServer, WebSocket } from 'ws';

function sendJson(ws, payload) {
  if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(payload));
}

const AUDIO_FRAME_BYTES = 640;
const AUDIO_FRAMES_PER_SECOND = 100;
const AUDIO_BURST_FRAMES = 200;
const MAX_RECEIVER_BUFFER = 256 * 1024;

/**
 * Presence, call state, half-duplex enforcement, and PCM audio forwarding.
 * `authorize` validates a session token and returns a fresh user row or null.
 */
export class Realtime {
  constructor({ db, config, authorize, isAllowedPair, logger = console }) {
    this.db = db;
    this.config = config;
    this.authorize = authorize;
    this.isAllowedPair = isAllowedPair;
    this.logger = logger;

    this.sockets = new Map(); // userId -> Set<ws>
    this.rooms = new Map(); // room key -> { key, name, members: Map<userId, { id, username, name }> }
    this.userRoom = new Map(); // userId -> room key
    this.calls = new Map(); // callId -> { callId, from, to, txWs, startedAt, timer }
    this.userCall = new Map(); // userId -> callId
    this.wss = new WebSocketServer({ noServer: true, maxPayload: 16 * 1024 });

    this.wss.on('connection', (ws) => this.#onConnection(ws));
    this.heartbeat = setInterval(() => this.#heartbeat(), 30_000);
    this.heartbeat.unref?.();
  }

  isOnline(userId) {
    const set = this.sockets.get(userId);
    return Boolean(set && set.size > 0);
  }

  statusOf(userId) {
    const row = this.db.prepare('SELECT status FROM users WHERE id = ?').get(userId);
    return row && row.status === 'busy' ? 'busy' : 'available';
  }

  onlineCount() {
    return this.sockets.size;
  }

  attach(server) {
    server.on('upgrade', (request, socket, head) => {
      let pathname = '';
      try {
        pathname = new URL(request.url, 'http://localhost').pathname;
      } catch {
        socket.destroy();
        return;
      }
      if (pathname !== '/ws') {
        socket.destroy();
        return;
      }
      this.wss.handleUpgrade(request, socket, head, (ws) => {
        this.wss.emit('connection', ws, request);
      });
    });
  }

  close() {
    clearInterval(this.heartbeat);
    for (const call of this.calls.values()) clearTimeout(call.timer);
    for (const ws of this.wss.clients) {
      try {
        ws.terminate();
      } catch {
        // ignore
      }
    }
    this.wss.close();
  }

  #heartbeat() {
    for (const ws of this.wss.clients) {
      if (ws.isAlive === false) {
        ws.terminate();
        continue;
      }
      ws.isAlive = false;
      try {
        ws.ping();
      } catch {
        // ignore
      }
    }
  }

  #sendToUser(userId, payload, binary = false) {
    const set = this.sockets.get(userId);
    if (!set) return 0;
    let count = 0;
    for (const ws of set) {
      if (ws.readyState !== WebSocket.OPEN) continue;
      if (binary && ws.bufferedAmount > MAX_RECEIVER_BUFFER) continue;
      try {
        if (binary) ws.send(payload, { binary: true });
        else ws.send(JSON.stringify(payload));
        count += 1;
      } catch {
        // A broken socket is cleaned up by its close handler.
      }
    }
    return count;
  }

  #presenceTargets(userId) {
    const rows = this.db
      .prepare(
        `SELECT friend_id AS id FROM friendships WHERE user_id = ?
         UNION
         SELECT user_id AS id FROM friendships WHERE friend_id = ?
         UNION
         SELECT other_id AS id FROM recent_contacts WHERE owner_id = ?
         UNION
         SELECT owner_id AS id FROM recent_contacts WHERE other_id = ?
         UNION
         SELECT other.user_id AS id FROM group_members mine
         JOIN group_members other ON other.group_id = mine.group_id
         WHERE mine.user_id = ?`,
      )
      .all(userId, userId, userId, userId, userId);
    return rows.map((row) => row.id).filter((id) => id !== userId);
  }

  #broadcastPresence(userId, online) {
    const targets = this.#presenceTargets(userId);
    const payload = { type: 'presence', userId, online, status: this.statusOf(userId) };
    for (const targetId of targets) {
      if (!this.isAllowedPair(userId, targetId)) continue;
      this.#sendToUser(targetId, payload);
    }
  }

  /** Call after a group is created, changed, or deleted. */
  groupsChanged(...userIds) {
    for (const id of new Set(userIds.filter(Boolean))) {
      this.#sendToUser(id, { type: 'groups_changed' });
    }
  }

  /** Call after a friend, block, or unblock change. */
  directoryChanged(...userIds) {
    for (const id of new Set(userIds.filter(Boolean))) {
      this.#sendToUser(id, { type: 'directory_changed' });
    }
  }

  /** Call after a friendship or block change so lists reflect online state. */
  refreshPresence(userId) {
    this.#broadcastPresence(userId, this.isOnline(userId));
  }

  /**
   * Close every live connection for a user. Used when a session is revoked
   * (password change or an unconfirmed account claimed by Google).
   */
  disconnectUser(userId) {
    const set = this.sockets.get(userId);
    if (!set) return;
    for (const ws of [...set]) {
      try {
        ws.close(4003, 'Session ended');
      } catch {
        try {
          ws.terminate();
        } catch {
          // ignore
        }
      }
      const timer = setTimeout(() => {
        try {
          ws.terminate();
        } catch {
          // ignore
        }
      }, 250);
      timer.unref?.();
    }
  }

  /** End a call immediately if a newly blocked pair is on it. */
  enforceBlock(a, b) {
    for (const call of [...this.calls.values()]) {
      if (call.groupId || call.roomKey) {
        // In a group or room call, the blocked pair stops hearing each other.
        const extra = call.roomKey ? { roomKey: call.roomKey } : { groupId: call.groupId };
        for (const [sender, listener] of [[a, b], [b, a]]) {
          if (call.from !== sender || !call.recipients.has(listener)) continue;
          call.recipients.delete(listener);
          if (this.userCall.get(listener) === call.callId) this.userCall.delete(listener);
          this.#sendToUser(listener, {
            type: 'ptt_ended',
            callId: call.callId,
            reason: 'blocked',
            peerId: sender,
            ...extra,
          });
        }
        if (call.recipients.size === 0) this.#endCall(call.callId, 'released');
        continue;
      }
      const pair = (call.from === a && call.to === b) || (call.from === b && call.to === a);
      if (pair) this.#endCall(call.callId, 'blocked');
    }
  }

  #onConnection(ws) {
    ws.isAlive = true;
    ws.userId = null;
    ws.on('pong', () => {
      ws.isAlive = true;
    });

    const authTimer = setTimeout(() => {
      if (!ws.userId) ws.close(4001, 'Authentication required');
    }, 5000);
    authTimer.unref?.();

    ws.on('message', (data, isBinary) => {
      try {
        // Ignore anything sent by a connection that is being closed.
        if (ws.readyState !== WebSocket.OPEN) return;
        if (!ws.userId) {
          if (isBinary) {
            ws.close(4002, 'Authenticate first');
            return;
          }
          this.#handleAuth(ws, data, authTimer);
          return;
        }
        if (isBinary) {
          this.#handleAudio(ws, data);
          return;
        }
        let message;
        try {
          message = JSON.parse(data.toString());
        } catch {
          return;
        }
        this.#handleControl(ws, message);
      } catch (error) {
        this.logger.error(`[ws:error] ${error.stack || error.message}`);
      }
    });

    ws.on('close', () => {
      clearTimeout(authTimer);
      this.#detach(ws);
    });
    ws.on('error', () => {
      // 'close' follows.
    });
  }

  #handleAuth(ws, data, authTimer) {
    let message;
    try {
      message = JSON.parse(data.toString());
    } catch {
      ws.close(4002, 'Bad auth frame');
      return;
    }
    if (message.type !== 'auth' || typeof message.token !== 'string') {
      ws.close(4002, 'Bad auth frame');
      return;
    }
    const user = this.authorize(message.token);
    if (!user) {
      sendJson(ws, { type: 'auth_error', message: 'Session expired. Sign in again.' });
      ws.close(4003, 'Invalid session');
      return;
    }
    clearTimeout(authTimer);
    ws.userId = user.id;
    let set = this.sockets.get(user.id);
    if (!set) {
      set = new Set();
      this.sockets.set(user.id, set);
    }
    const wasOffline = set.size === 0;
    set.add(ws);
    sendJson(ws, { type: 'auth_ok', user: { id: user.id, username: user.username } });
    if (wasOffline) this.#broadcastPresence(user.id, true);
  }

  #detach(ws) {
    const userId = ws.userId;
    if (!userId) return;
    // A transmitting socket going away always ends its call. A receiver's call
    // ends when their last socket is gone.
    const callId = this.userCall.get(userId);
    if (callId) {
      const call = this.calls.get(callId);
      if (call) {
        if (call.groupId || call.roomKey) {
          if (call.txWs === ws || call.from === userId) {
            this.#endCall(callId, 'peer_left');
          } else if (call.recipients.has(userId)) {
            const lastSocket = ![...(this.sockets.get(userId) || [])].some((other) => other !== ws);
            if (lastSocket) {
              call.recipients.delete(userId);
              if (this.userCall.get(userId) === callId) this.userCall.delete(userId);
              if (call.recipients.size === 0) this.#endCall(callId, 'peer_left');
            }
          }
        } else if (call.txWs === ws || call.from === userId) {
          this.#endCall(callId, 'peer_left');
        } else if (![...(this.sockets.get(call.to) || [])].some((other) => other !== ws)) {
          this.#endCall(callId, 'peer_left');
        }
      }
    }

    const set = this.sockets.get(userId);
    if (!set) return;
    set.delete(ws);
    if (set.size === 0) {
      this.sockets.delete(userId);
      this.#leaveRoom(userId);
      this.#broadcastPresence(userId, false);
    }
  }

  #roomPayload(key) {
    const room = this.rooms.get(key);
    if (!room) return null;
    return {
      key: room.key,
      name: room.name,
      members: [...room.members.values()].map((m) => ({
        id: m.id,
        username: m.username,
        name: m.name,
        online: true,
        status: this.statusOf(m.id),
      })),
    };
  }

  #leaveRoom(userId, notifySelf = false) {
    const key = this.userRoom.get(userId);
    if (!key) return;
    this.userRoom.delete(userId);
    const room = this.rooms.get(key);
    if (!room) return;

    // A room call role for this user ends when they leave the room.
    const callId = this.userCall.get(userId);
    if (callId) {
      const call = this.calls.get(callId);
      if (call && call.roomKey === key) {
        if (call.from === userId) {
          this.#endCall(callId, 'released');
        } else {
          call.recipients.delete(userId);
          this.userCall.delete(userId);
          if (call.recipients.size === 0) this.#endCall(callId, 'released');
        }
      }
    }

    room.members.delete(userId);
    if (notifySelf) this.#sendToUser(userId, { type: 'room_left', key });
    if (room.members.size === 0) {
      this.rooms.delete(key);
      return;
    }
    const payload = this.#roomPayload(key);
    for (const id of room.members.keys()) this.#sendToUser(id, { type: 'room_members', room: payload });
  }

  #joinRoom(userId, rawName) {
    const name = String(rawName || '').trim().replace(/\s+/g, ' ').slice(0, 40);
    if (name.length < 2) {
      this.#sendToUser(userId, { type: 'room_error', message: 'Room name must be 2 to 40 characters.' });
      return;
    }
    const key = name.toLowerCase();
    const user = this.db.prepare('SELECT id, username, name, email_verified FROM users WHERE id = ?').get(userId);
    if (!user || !user.email_verified) {
      this.#sendToUser(userId, { type: 'room_error', message: 'Confirm your email before you join a room.' });
      return;
    }
    const current = this.userRoom.get(userId);
    if (current === key) {
      this.#sendToUser(userId, { type: 'room_joined', room: this.#roomPayload(key) });
      return;
    }
    if (current) this.#leaveRoom(userId, true);
    let room = this.rooms.get(key);
    if (!room) {
      room = { key, name, members: new Map() };
      this.rooms.set(key, room);
    }
    room.members.set(userId, { id: user.id, username: user.username, name: user.name });
    this.userRoom.set(userId, key);
    const payload = this.#roomPayload(key);
    this.#sendToUser(userId, { type: 'room_joined', room: payload });
    for (const id of room.members.keys()) {
      if (id !== userId) this.#sendToUser(id, { type: 'room_members', room: payload });
    }
  }

  #handleControl(ws, message) {
    const userId = ws.userId;
    switch (message.type) {
      case 'ping':
        sendJson(ws, { type: 'pong' });
        break;
      case 'status_set':
        this.#setStatus(userId, message.status);
        break;
      case 'ptt_start':
        this.#startPtt(ws, userId, String(message.to || ''));
        break;
      case 'group_ptt_start':
        this.#startGroupPtt(ws, userId, String(message.groupId || ''));
        break;
      case 'room_join':
        this.#joinRoom(userId, message.name);
        break;
      case 'room_leave':
        this.#leaveRoom(userId, true);
        break;
      case 'room_ptt_start':
        this.#startRoomPtt(ws, userId, String(message.key || ''));
        break;
      case 'ptt_stop':
        this.#stopPtt(userId, message.callId ? String(message.callId) : null);
        break;
      default:
        break;
    }
  }

  #deny(ws, reason, text, extra = {}) {
    sendJson(ws, { type: 'ptt_denied', reason, message: text, ...extra });
  }

  #setStatus(userId, raw) {
    const status = raw === 'busy' ? 'busy' : raw === 'available' ? 'available' : null;
    if (!status) return;
    this.db.prepare('UPDATE users SET status = ? WHERE id = ?').run(status, userId);
    if (this.isOnline(userId)) this.#broadcastPresence(userId, true);
  }

  #startPtt(ws, userId, toUserId) {
    const mine = this.userCall.get(userId);
    if (mine) {
      const active = this.calls.get(mine);
      if (active && active.from === userId) return; // already transmitting
      this.#deny(ws, 'receiving', 'You are listening. Wait for the other person to finish.', { to: toUserId });
      return;
    }
    if (!toUserId || toUserId === userId) {
      this.#deny(ws, 'unavailable', 'Pick a person to talk to first.', { to: toUserId });
      return;
    }
    const sender = this.db
      .prepare('SELECT id, username, name, email_verified FROM users WHERE id = ?')
      .get(userId);
    if (!sender || !sender.email_verified) {
      this.#deny(ws, 'unverified', 'Confirm your email before you use push-to-talk.', { to: toUserId });
      return;
    }
    if (!this.isAllowedPair(userId, toUserId)) {
      this.#deny(ws, 'unavailable', 'User is not available.', { to: toUserId });
      return;
    }
    const target = this.db
      .prepare('SELECT id, username, name, email_verified FROM users WHERE id = ?')
      .get(toUserId);
    if (!target || !target.email_verified) {
      this.#deny(ws, 'offline', 'User is offline', { to: toUserId });
      return;
    }
    if (!this.isOnline(toUserId)) {
      this.#deny(ws, 'offline', 'User is offline', { to: toUserId });
      return;
    }
    if (this.statusOf(toUserId) === 'busy') {
      this.#deny(ws, 'busy', 'User is busy. Try again later.', { to: toUserId });
      return;
    }
    if (this.userCall.has(toUserId)) {
      this.#deny(ws, 'busy', 'User is busy. Try again in a moment.', { to: toUserId });
      return;
    }

    const callId = crypto.randomUUID();
    const timer = setTimeout(() => this.#endCall(callId, 'timeout'), this.config.maxPttCallMs);
    timer.unref?.();
    const now = Date.now();
    const call = {
      callId,
      from: userId,
      to: toUserId,
      txWs: ws,
      startedAt: now,
      timer,
      audioTokens: AUDIO_BURST_FRAMES,
      audioAt: now,
    };
    this.calls.set(callId, call);
    this.userCall.set(userId, callId);
    this.userCall.set(toUserId, callId);

    const upsertRecent = this.db.prepare(
      `INSERT INTO recent_contacts (owner_id, other_id, last_at) VALUES (?, ?, ?)
       ON CONFLICT(owner_id, other_id) DO UPDATE SET last_at = excluded.last_at`,
    );
    upsertRecent.run(userId, toUserId, now);
    upsertRecent.run(toUserId, userId, now);

    const senderSummary = { id: sender.id, username: sender.username, name: sender.name };
    const targetSummary = { id: target.id, username: target.username, name: target.name };
    this.#sendToUser(userId, {
      type: 'ptt_started',
      callId,
      to: toUserId,
      peer: targetSummary,
    });
    this.#sendToUser(toUserId, {
      type: 'incoming_ptt',
      callId,
      from: senderSummary,
    });
    this.directoryChanged(userId, toUserId);
  }

  #startGroupPtt(ws, userId, groupId) {
    const mine = this.userCall.get(userId);
    if (mine) {
      const active = this.calls.get(mine);
      if (active && active.from === userId) return; // already transmitting
      this.#deny(ws, 'receiving', 'You are listening. Wait for the other person to finish.', {
        to: '',
        groupId,
      });
      return;
    }
    const sender = this.db
      .prepare('SELECT id, username, name, email_verified FROM users WHERE id = ?')
      .get(userId);
    if (!sender || !sender.email_verified) {
      this.#deny(ws, 'unverified', 'Confirm your email before you use push-to-talk.', { to: '', groupId });
      return;
    }
    const group = this.db.prepare('SELECT id, name FROM groups WHERE id = ?').get(groupId);
    const isMember = group
      ? this.db.prepare('SELECT 1 AS hit FROM group_members WHERE group_id = ? AND user_id = ?').get(groupId, userId)
      : null;
    if (!group || !isMember) {
      this.#deny(ws, 'unavailable', 'Group is not available.', { to: '', groupId });
      return;
    }
    const members = this.db
      .prepare(
        `SELECT u.id FROM group_members m JOIN users u ON u.id = m.user_id
         WHERE m.group_id = ? AND m.user_id <> ? AND u.email_verified = 1`,
      )
      .all(groupId, userId)
      .map((row) => row.id);
    if (members.length === 0) {
      this.#deny(ws, 'empty', 'Add friends to the group first.', { to: '', groupId });
      return;
    }
    const reachable = members.filter((id) => this.isOnline(id) && this.isAllowedPair(userId, id));
    if (reachable.length === 0) {
      this.#deny(ws, 'offline', 'No one in the group is online.', { to: '', groupId });
      return;
    }
    const recipients = reachable.filter((id) => !this.userCall.has(id) && this.statusOf(id) !== 'busy');
    if (recipients.length === 0) {
      this.#deny(ws, 'busy', 'Group members are busy. Try again in a moment.', { to: '', groupId });
      return;
    }

    const callId = crypto.randomUUID();
    const timer = setTimeout(() => this.#endCall(callId, 'timeout'), this.config.maxPttCallMs);
    timer.unref?.();
    const now = Date.now();
    const call = {
      callId,
      from: userId,
      to: null,
      groupId: group.id,
      recipients: new Set(recipients),
      txWs: ws,
      startedAt: now,
      timer,
      audioTokens: AUDIO_BURST_FRAMES,
      audioAt: now,
    };
    this.calls.set(callId, call);
    this.userCall.set(userId, callId);
    for (const id of recipients) this.userCall.set(id, callId);

    const senderSummary = { id: sender.id, username: sender.username, name: sender.name };
    const groupSummary = { id: group.id, name: group.name };
    this.#sendToUser(userId, {
      type: 'ptt_started',
      callId,
      to: '',
      groupId: group.id,
      group: groupSummary,
      recipients: recipients.length,
    });
    for (const id of recipients) {
      this.#sendToUser(id, {
        type: 'incoming_ptt',
        callId,
        from: senderSummary,
        group: groupSummary,
      });
    }
  }

  #startRoomPtt(ws, userId, rawKey) {
    const key = String(rawKey || '').toLowerCase();
    const mine = this.userCall.get(userId);
    if (mine) {
      const active = this.calls.get(mine);
      if (active && active.from === userId) return; // already transmitting
      this.#deny(ws, 'receiving', 'You are listening. Wait for the other person to finish.', { to: '', roomKey: key });
      return;
    }
    const sender = this.db
      .prepare('SELECT id, username, name, email_verified FROM users WHERE id = ?')
      .get(userId);
    if (!sender || !sender.email_verified) {
      this.#deny(ws, 'unverified', 'Confirm your email before you use push-to-talk.', { to: '', roomKey: key });
      return;
    }
    const room = this.rooms.get(key);
    if (!room || this.userRoom.get(userId) !== key) {
      this.#deny(ws, 'unavailable', 'You are not in that room.', { to: '', roomKey: key });
      return;
    }
    const memberIds = [...room.members.keys()].filter((id) => id !== userId);
    if (memberIds.length === 0) {
      this.#deny(ws, 'empty', 'No one else is in the room.', { to: '', roomKey: key });
      return;
    }
    const members = memberIds.filter(
      (id) => this.isAllowedPair(userId, id) && !this.userCall.has(id) && this.statusOf(id) !== 'busy',
    );
    if (members.length === 0) {
      this.#deny(ws, 'busy', 'Other people in the room are busy. Try again in a moment.', { to: '', roomKey: key });
      return;
    }

    const callId = crypto.randomUUID();
    const timer = setTimeout(() => this.#endCall(callId, 'timeout'), this.config.maxPttCallMs);
    timer.unref?.();
    const now = Date.now();
    const call = {
      callId,
      from: userId,
      to: null,
      roomKey: key,
      recipients: new Set(members),
      txWs: ws,
      startedAt: now,
      timer,
      audioTokens: AUDIO_BURST_FRAMES,
      audioAt: now,
    };
    this.calls.set(callId, call);
    this.userCall.set(userId, callId);
    for (const id of members) this.userCall.set(id, callId);

    const senderSummary = { id: sender.id, username: sender.username, name: sender.name };
    const roomSummary = { key: room.key, name: room.name };
    this.#sendToUser(userId, {
      type: 'ptt_started',
      callId,
      to: '',
      roomKey: room.key,
      room: roomSummary,
      recipients: members.length,
    });
    for (const id of members) {
      this.#sendToUser(id, {
        type: 'incoming_ptt',
        callId,
        from: senderSummary,
        room: roomSummary,
      });
    }
  }

  #stopPtt(userId, callId) {
    const activeId = this.userCall.get(userId);
    if (!activeId) return;
    if (callId && callId !== activeId) return;
    const call = this.calls.get(activeId);
    if (!call) return;
    // Only the transmitter can release a call. A receiver waits for ptt_ended.
    if (call.from !== userId) return;
    this.#endCall(activeId, 'released');
  }

  #endCall(callId, reason) {
    const call = this.calls.get(callId);
    if (!call) return;
    clearTimeout(call.timer);
    this.calls.delete(callId);
    if (this.userCall.get(call.from) === callId) this.userCall.delete(call.from);

    if (call.groupId || call.roomKey) {
      const extra = call.roomKey ? { roomKey: call.roomKey } : { groupId: call.groupId };
      for (const id of call.recipients) {
        if (this.userCall.get(id) === callId) this.userCall.delete(id);
        this.#sendToUser(id, { type: 'ptt_ended', callId, reason, peerId: call.from, ...extra });
      }
      this.#sendToUser(call.from, { type: 'ptt_ended', callId, reason, peerId: '', ...extra });
      return;
    }

    if (this.userCall.get(call.to) === callId) this.userCall.delete(call.to);

    const payloadFor = (peerId) => ({
      type: 'ptt_ended',
      callId,
      reason,
      peerId,
    });
    this.#sendToUser(call.from, payloadFor(call.to));
    this.#sendToUser(call.to, payloadFor(call.from));
  }

  #handleAudio(ws, data) {
    const callId = this.userCall.get(ws.userId);
    if (!callId) return;
    const call = this.calls.get(callId);
    if (!call || call.txWs !== ws) return;
    if (!Buffer.isBuffer(data) || data.length === 0 || data.length > AUDIO_FRAME_BYTES) return;

    if (call.groupId || call.roomKey) {
      // The app sends 50 frames per second. Allow a burst for a slow network,
      // then drop frames from a client that floods the call.
      const now = Date.now();
      const refill = ((now - call.audioAt) / 1000) * AUDIO_FRAMES_PER_SECOND;
      call.audioTokens = Math.min(AUDIO_BURST_FRAMES, call.audioTokens + refill);
      call.audioAt = now;
      if (call.audioTokens < 1) return;
      call.audioTokens -= 1;
      for (const id of [...call.recipients]) {
        if (this.isAllowedPair(call.from, id)) this.#sendToUser(id, data, true);
      }
      return;
    }

    if (!this.isAllowedPair(call.from, call.to)) {
      this.#endCall(callId, 'blocked');
      return;
    }

    // The app sends 50 frames per second. Allow a burst for a slow network,
    // then drop frames from a client that floods the call.
    const now = Date.now();
    const refill = ((now - call.audioAt) / 1000) * AUDIO_FRAMES_PER_SECOND;
    call.audioTokens = Math.min(AUDIO_BURST_FRAMES, call.audioTokens + refill);
    call.audioAt = now;
    if (call.audioTokens < 1) return;
    call.audioTokens -= 1;

    this.#sendToUser(call.to, data, true);
  }
}
