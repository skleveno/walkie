import crypto from 'node:crypto';
import express from 'express';
import { OAuth2Client } from 'google-auth-library';
import { Realtime } from './realtime.js';
import { emailLayout, escapeHtml } from './mail.js';
import {
  hashPassword,
  verifyPassword,
  signToken,
  verifyToken,
  randomToken,
  hashToken,
  normalizeEmail,
  isValidEmail,
  normalizePhone,
  isValidPhone,
  normalizeUsername,
  isValidUsername,
} from './security.js';

const EMAIL_VERIFY_MS = 24 * 60 * 60 * 1000;
const EMAIL_CHANGE_MS = 2 * 60 * 60 * 1000;
const GOOGLE_PENDING_MS = '10m';
const SESSION_MS = '30d';

function escapeLike(value) {
  return String(value).replaceAll('\\', '\\\\').replaceAll('%', '\\%').replaceAll('_', '\\_');
}

function nowMs() {
  return Date.now();
}

function publicUser(row) {
  const hasPassword = Boolean(row.password_hash);
  const hasGoogle = Boolean(row.google_sub);
  return {
    id: row.id,
    name: row.name,
    email: row.email,
    phone: row.phone || '',
    username: row.username,
    emailVerified: Boolean(row.email_verified),
    hasPassword,
    provider: hasGoogle && hasPassword ? 'both' : hasGoogle ? 'google' : 'password',
  };
}

function summary(row, online, status = 'available') {
  return {
    id: row.id,
    username: row.username,
    name: row.name,
    online: Boolean(online),
    status: status === 'busy' ? 'busy' : 'available',
  };
}

function htmlPage(title, message, ok, action = null) {
  const actionHtml = action
    ? `<form method="post" action="/verify-email" style="margin:22px 0 4px"><input type="hidden" name="token" value="${escapeHtml(action.token)}"><button type="submit" style="background:#19c37d;color:#07120d;border:0;border-radius:8px;padding:12px 20px;font-size:15px;font-weight:700;cursor:pointer">${escapeHtml(action.label)}</button></form>`
    : '';
  return `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${escapeHtml(title)} — Walkie</title><style>
body{margin:0;background:#0b0d0c;color:#eff2ed;font-family:Arial,Helvetica,sans-serif;display:flex;min-height:100vh;align-items:center;justify-content:center;padding:24px;box-sizing:border-box}
.card{max-width:460px;width:100%;background:#151917;border:1px solid #2a332e;border-radius:18px;padding:30px}
.tag{color:#19c37d;letter-spacing:3px;font-weight:700;font-size:12px;margin-bottom:16px}
h1{font-size:24px;margin:0 0 12px;color:${ok ? '#19c37d' : '#ff6b5e'}}
p{line-height:1.55;color:#cbd2cc;margin:0 0 16px}
.small{font-size:13px;color:#89938c}
</style></head><body><div class="card"><div class="tag">WALKIE</div><h1>${escapeHtml(title)}</h1><p>${escapeHtml(message)}</p>${actionHtml}<p class="small">You can close this page and return to the Walkie app.</p></div></body></html>`;
}

function bearer(req) {
  const header = req.get('authorization') || '';
  const match = /^Bearer\s+(.+)$/i.exec(header);
  return match ? match[1] : null;
}

function fail(res, status, code, message) {
  return res.status(status).json({ error: { code, message } });
}

function tooMany(res, retryAfterSeconds) {
  res.set('Retry-After', String(retryAfterSeconds));
  return fail(res, 429, 'TOO_MANY_ATTEMPTS', 'Too many tries. Wait a few minutes and try again.');
}

function asyncRoute(handler) {
  return (req, res, next) => Promise.resolve(handler(req, res, next)).catch(next);
}

/** Small in-memory fixed-window counter. The server runs as one process. */
function createRateLimiter({ windowMs, max }) {
  const entries = new Map();
  function current(key, now) {
    let entry = entries.get(key);
    if (!entry || entry.resetAt <= now) {
      entry = { count: 0, resetAt: now + windowMs };
      entries.set(key, entry);
      if (entries.size > 1000) {
        for (const [oldKey, oldEntry] of entries) {
          if (oldEntry.resetAt <= now) entries.delete(oldKey);
        }
        while (entries.size > 5000) {
          const oldest = entries.keys().next().value;
          if (oldest === undefined) break;
          entries.delete(oldest);
        }
      }
    }
    return entry;
  }
  return {
    blockedFor(key) {
      const now = Date.now();
      const entry = entries.get(key);
      if (!entry || entry.resetAt <= now || entry.count < max) return 0;
      return Math.max(1, Math.ceil((entry.resetAt - now) / 1000));
    },
    record(key) {
      current(key, Date.now()).count += 1;
    },
    clear(key) {
      entries.delete(key);
    },
  };
}

/**
 * Builds the Express app and WebSocket realtime service.
 * Dependencies are injectable so the backend can be tested without Google.
 */
export function createWalkieApp({ config, db, mailer, googleVerifier = null, logger = console }) {
  const app = express();
  app.disable('x-powered-by');
  app.set('trust proxy', config.production ? 1 : false);
  app.use((_req, res, next) => {
    res.set('X-Content-Type-Options', 'nosniff');
    res.set('X-Frame-Options', 'DENY');
    res.set('Referrer-Policy', 'no-referrer');
    next();
  });
  app.use(express.json({ limit: '64kb' }));
  app.use(express.urlencoded({ extended: false, limit: '8kb' }));

  const oauthClient = config.googleClientId ? new OAuth2Client() : null;
  const verifyGoogle =
    googleVerifier ||
    (async (idToken) => {
      if (!oauthClient) throw new Error('Google sign-in is not configured.');
      const ticket = await oauthClient.verifyIdToken({
        idToken,
        audience: config.googleClientId,
      });
      return ticket.getPayload();
    });

  const limiters = {
    signup: createRateLimiter({ windowMs: 60 * 60 * 1000, max: 20 }),
    google: createRateLimiter({ windowMs: 15 * 60 * 1000, max: 60 }),
    loginIp: createRateLimiter({ windowMs: 15 * 60 * 1000, max: 100 }),
    loginFailures: createRateLimiter({ windowMs: 15 * 60 * 1000, max: 10 }),
    resend: createRateLimiter({ windowMs: 15 * 60 * 1000, max: 5 }),
    emailChange: createRateLimiter({ windowMs: 60 * 60 * 1000, max: 5 }),
    passwordFailures: createRateLimiter({ windowMs: 15 * 60 * 1000, max: 10 }),
  };

  const isAllowedPair = (a, b) => {
    if (!a || !b || a === b) return false;
    const row = db
      .prepare(
        `SELECT 1 AS hit FROM blocks
         WHERE (blocker_id = ? AND blocked_id = ?) OR (blocker_id = ? AND blocked_id = ?)`,
      )
      .get(a, b, b, a);
    return !row;
  };

  function userFromSessionToken(token) {
    if (!token) return null;
    try {
      const payload = verifyToken(token, config.jwtSecret);
      if (payload.typ !== 'session') return null;
      const row = db.prepare('SELECT * FROM users WHERE id = ?').get(payload.sub);
      if (!row || Number(payload.tv) !== Number(row.token_version)) return null;
      return row;
    } catch {
      return null;
    }
  }

  const realtime = new Realtime({
    db,
    config,
    authorize: userFromSessionToken,
    isAllowedPair,
    logger,
  });

  function issueSession(user) {
    return signToken({ sub: user.id, tv: user.token_version, typ: 'session' }, config.jwtSecret, SESSION_MS);
  }

  function requireAuth(req, res, next) {
    const user = userFromSessionToken(bearer(req));
    if (!user) return fail(res, 401, 'UNAUTHORIZED', 'Your session has ended. Sign in again.');
    req.user = user;
    return next();
  }

  function requireVerified(req, res, next) {
    if (!req.user.email_verified) {
      return fail(res, 403, 'EMAIL_NOT_VERIFIED', 'Confirm your email first.');
    }
    return next();
  }

  function requestBase(req) {
    if (config.publicUrl) return config.publicUrl;
    return `${req.protocol}://${req.get('host')}`;
  }

  function emailUnavailable(res) {
    return fail(
      res,
      503,
      'EMAIL_NOT_CONFIGURED',
      'Email is not set up on the server yet. Ask the server owner to set up email, or use Google sign-in.',
    );
  }

  function includeDevToken(response, raw) {
    // Only local development without email settings gets the in-app confirm button.
    if (!config.production && !mailer.configured) response.devVerificationToken = raw;
    return response;
  }

  function createEmailToken(userId, kind, newEmail = null, ttlMs = EMAIL_VERIFY_MS) {
    db.prepare('UPDATE email_tokens SET used_at = ? WHERE user_id = ? AND kind = ? AND used_at IS NULL').run(
      nowMs(),
      userId,
      kind,
    );
    const raw = randomToken();
    db.prepare(
      `INSERT INTO email_tokens (id, user_id, kind, new_email, token_hash, expires_at, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?)`,
    ).run(crypto.randomUUID(), userId, kind, newEmail, hashToken(raw), nowMs() + ttlMs, nowMs());
    return raw;
  }

  function loadEmailToken(raw, expectedKind = null) {
    if (!raw || typeof raw !== 'string') return { ok: false, error: 'This link is not valid.' };
    const token = db.prepare('SELECT * FROM email_tokens WHERE token_hash = ?').get(hashToken(raw));
    if (!token) return { ok: false, error: 'This link is not valid.' };
    if (token.used_at) return { ok: false, error: 'This link was already used.' };
    if (token.expires_at < nowMs()) return { ok: false, error: 'This link has expired. Request a new email.' };
    if (expectedKind && token.kind !== expectedKind) return { ok: false, error: 'This link is not valid.' };
    const user = db.prepare('SELECT * FROM users WHERE id = ?').get(token.user_id);
    if (!user) return { ok: false, error: 'This link is not valid.' };
    return { ok: true, token, user };
  }

  function inspectEmailToken(raw) {
    const found = loadEmailToken(raw);
    if (!found.ok) return found;
    return { ok: true, kind: found.token.kind };
  }

  function consumeEmailToken(raw, expectedKind = null) {
    const found = loadEmailToken(raw, expectedKind);
    if (!found.ok) return found;
    const { token, user } = found;

    if (token.kind === 'verify') {
      db.exec('BEGIN IMMEDIATE');
      try {
        db.prepare('UPDATE users SET email_verified = 1 WHERE id = ?').run(user.id);
        db.prepare('UPDATE email_tokens SET used_at = ? WHERE id = ?').run(nowMs(), token.id);
        db.exec('COMMIT');
      } catch (error) {
        db.exec('ROLLBACK');
        throw error;
      }
      const fresh = db.prepare('SELECT * FROM users WHERE id = ?').get(user.id);
      realtime.directoryChanged(user.id);
      return { ok: true, kind: 'verify', user: fresh };
    }

    if (token.kind === 'change_email') {
      const newEmail = normalizeEmail(token.new_email);
      if (!isValidEmail(newEmail)) return { ok: false, error: 'This link is not valid.' };
      const taken = db.prepare('SELECT id FROM users WHERE email_lower = ? AND id <> ?').get(newEmail, user.id);
      if (taken) return { ok: false, error: 'That email is now used by another account.' };
      db.exec('BEGIN IMMEDIATE');
      try {
        db.prepare('UPDATE users SET email = ?, email_lower = ?, email_verified = 1 WHERE id = ?').run(
          newEmail,
          newEmail,
          user.id,
        );
        db.prepare('UPDATE email_tokens SET used_at = ? WHERE id = ?').run(nowMs(), token.id);
        db.exec('COMMIT');
      } catch (error) {
        db.exec('ROLLBACK');
        throw error;
      }
      const fresh = db.prepare('SELECT * FROM users WHERE id = ?').get(user.id);
      realtime.directoryChanged(user.id);
      return { ok: true, kind: 'change_email', user: fresh, oldEmail: user.email, newEmail };
    }

    return { ok: false, error: 'This link is not valid.' };
  }

  async function sendVerificationEmail(user, rawToken, base) {
    const link = `${base}/verify-email?token=${encodeURIComponent(rawToken)}`;
    return mailer.send({
      to: user.email,
      subject: 'Confirm your Walkie email',
      text: `Hi ${user.name},\n\nConfirm your email for Walkie:\n${link}\n\nOpen the link and tap Confirm email. This link expires in 24 hours.`,
      html: emailLayout(
        'Confirm your email',
        [`Hi ${user.name}, confirm this email address to finish setting up your Walkie account.`, 'This link expires in 24 hours.'],
        { url: link, label: 'Confirm email' },
      ),
    });
  }

  async function sendEmailChange(user, newEmail, rawToken, base) {
    const link = `${base}/verify-email?token=${encodeURIComponent(rawToken)}`;
    return mailer.send({
      to: newEmail,
      subject: 'Confirm your new Walkie email',
      text: `Hi ${user.name},\n\nConfirm this address as your new Walkie email:\n${link}\n\nOpen the link and tap Confirm email. This link expires in 2 hours. Your current email (${user.email}) stays active until you confirm.`,
      html: emailLayout(
        'Confirm your new email',
        [
          `Hi ${user.name}, confirm this address as your new Walkie email.`,
          `Your current email (${user.email}) stays active until you confirm. This link expires in 2 hours.`,
        ],
        { url: link, label: 'Confirm new email' },
      ),
    });
  }

  async function sendPasswordNotice(user, wasSet) {
    const when = new Date().toUTCString();
    const title = wasSet ? 'Your Walkie password was set' : 'Your Walkie password was changed';
    const text = `Hi ${user.name},\n\n${wasSet ? 'A password was set' : 'Your password was changed'} for your Walkie account (${user.email}) at ${when}.\n\nIf this was not you, contact the server owner right away.`;
    return mailer.send({
      to: user.email,
      subject: title,
      text,
      html: emailLayout(title, [
        `Hi ${user.name}, ${wasSet ? 'a password was set' : 'your password was changed'} for your Walkie account at ${when}.`,
        'If this was not you, contact the server owner right away.',
      ]),
    });
  }

  // ---------------------------------------------------------------------------
  // Public routes
  // ---------------------------------------------------------------------------

  app.get('/healthz', (_req, res) => {
    res.json({
      ok: true,
      service: 'walkie-backend',
      online: realtime.onlineCount(),
      emailConfigured: mailer.configured,
      googleSignInEnabled: Boolean(config.googleClientId),
    });
  });

  app.get('/api/config', (_req, res) => {
    res.json({
      googleClientId: config.googleClientId || null,
      googleSignInEnabled: Boolean(config.googleClientId),
      emailConfigured: mailer.configured,
    });
  });

  app.post(
    '/api/auth/signup',
    asyncRoute(async (req, res) => {
      if (config.production && !mailer.configured) return emailUnavailable(res);
      const ip = req.ip || 'unknown';
      const wait = limiters.signup.blockedFor(ip);
      if (wait) return tooMany(res, wait);
      limiters.signup.record(ip);

      const body = req.body || {};
      const name = String(body.name || '').trim();
      const email = normalizeEmail(body.email);
      const phone = normalizePhone(body.phone);
      const username = normalizeUsername(body.username);
      const password = String(body.password || '');
      const confirmPassword = String(body.confirmPassword || '');

      if (name.length < 2 || name.length > 80) return fail(res, 400, 'INVALID_NAME', 'Enter your name.');
      if (!isValidEmail(email)) return fail(res, 400, 'INVALID_EMAIL', 'Enter a valid email address.');
      if (!isValidPhone(phone)) return fail(res, 400, 'INVALID_PHONE', 'Enter a valid phone number.');
      if (!isValidUsername(username)) {
        return fail(res, 400, 'INVALID_USERNAME', 'Username must be 3 to 20 letters, numbers, or underscores.');
      }
      if (password.length < 8) return fail(res, 400, 'WEAK_PASSWORD', 'Password must be at least 8 characters.');
      if (password.length > 128) return fail(res, 400, 'WEAK_PASSWORD', 'Password is too long.');
      if (password !== confirmPassword) return fail(res, 400, 'PASSWORD_MISMATCH', 'Passwords do not match.');

      if (db.prepare('SELECT 1 FROM users WHERE username_lower = ?').get(username.toLowerCase())) {
        return fail(res, 409, 'USERNAME_TAKEN', 'That username is already taken.');
      }
      if (db.prepare('SELECT 1 FROM users WHERE email_lower = ?').get(email)) {
        return fail(res, 409, 'EMAIL_TAKEN', 'An account with this email already exists.');
      }

      const id = crypto.randomUUID();
      const passwordHash = await hashPassword(password);
      try {
        db.prepare(
          `INSERT INTO users (id, name, email, email_lower, phone, phone_norm, username, username_lower, password_hash, email_verified, created_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)`,
        ).run(id, name, email, email, phone, phone, username, username.toLowerCase(), passwordHash, nowMs());
      } catch (error) {
        if (String(error.message).includes('username_lower')) {
          return fail(res, 409, 'USERNAME_TAKEN', 'That username is already taken.');
        }
        if (String(error.message).includes('email_lower')) {
          return fail(res, 409, 'EMAIL_TAKEN', 'An account with this email already exists.');
        }
        throw error;
      }

      const user = db.prepare('SELECT * FROM users WHERE id = ?').get(id);
      const raw = createEmailToken(id, 'verify');
      const result = await sendVerificationEmail(user, raw, requestBase(req));
      const response = { token: issueSession(user), user: publicUser(user), emailSent: result.sent };
      return res.status(201).json(includeDevToken(response, raw));
    }),
  );

  app.post(
    '/api/auth/login',
    asyncRoute(async (req, res) => {
      const body = req.body || {};
      const email = normalizeEmail(body.email);
      const password = String(body.password || '');
      if (!email || !password) return fail(res, 400, 'MISSING_FIELDS', 'Enter your email and password.');

      const ip = req.ip || 'unknown';
      const waitIp = limiters.loginIp.blockedFor(ip);
      if (waitIp) return tooMany(res, waitIp);
      limiters.loginIp.record(ip);

      const failureKey = `${ip}:${email}`;
      const wait = limiters.loginFailures.blockedFor(failureKey);
      if (wait) return tooMany(res, wait);

      const user = db.prepare('SELECT * FROM users WHERE email_lower = ?').get(email);
      if (!user) {
        limiters.loginFailures.record(failureKey);
        return fail(res, 401, 'BAD_CREDENTIALS', 'Email or password is not correct.');
      }
      if (!user.password_hash) {
        limiters.loginFailures.record(failureKey);
        return fail(res, 401, 'GOOGLE_ACCOUNT', 'This account uses Google sign-in. Use Continue with Google.');
      }
      const passwordOk = await verifyPassword(password, user.password_hash);
      if (!passwordOk) {
        limiters.loginFailures.record(failureKey);
        return fail(res, 401, 'BAD_CREDENTIALS', 'Email or password is not correct.');
      }
      limiters.loginFailures.clear(failureKey);
      return res.json({ token: issueSession(user), user: publicUser(user) });
    }),
  );

  app.post(
    '/api/auth/google',
    asyncRoute(async (req, res) => {
      if (!config.googleClientId) {
        return fail(res, 503, 'GOOGLE_NOT_CONFIGURED', 'Google sign-in is not set up on the server yet.');
      }
      const ip = req.ip || 'unknown';
      const wait = limiters.google.blockedFor(ip);
      if (wait) return tooMany(res, wait);
      limiters.google.record(ip);

      const idToken = String((req.body || {}).idToken || '');
      const desiredUsername = (req.body || {}).username;
      if (!idToken) return fail(res, 400, 'MISSING_TOKEN', 'Google did not return a sign-in token.');

      let payload;
      try {
        payload = await verifyGoogle(idToken);
      } catch (error) {
        logger.error(`[google:verify] ${error.message}`);
        return fail(res, 401, 'GOOGLE_TOKEN_INVALID', 'Google sign-in could not be verified. Try again.');
      }
      if (!payload || !payload.sub || !payload.email || payload.email_verified !== true) {
        return fail(res, 401, 'GOOGLE_TOKEN_INVALID', 'Google did not return a confirmed email address.');
      }

      const email = normalizeEmail(payload.email);
      const name = String(payload.name || payload.given_name || email.split('@')[0]).trim().slice(0, 80) || 'Walkie user';
      // A phone number is not a security secret (anyone can type one at sign-up).
      const phone = normalizePhone(payload.phone_number || (req.body || {}).phone || '');
      const validPhone = isValidPhone(phone) ? phone : '';

      let user = db.prepare('SELECT * FROM users WHERE google_sub = ?').get(payload.sub);
      if (!user) {
        user = db.prepare('SELECT * FROM users WHERE email_lower = ?').get(email);
        if (user) {
          if (user.google_sub && user.google_sub !== payload.sub) {
            return fail(res, 409, 'EMAIL_IN_USE', 'This email is linked to a different Google account.');
          }
          if (!user.email_verified) {
            // Google has proven ownership of this email. Take over the unconfirmed
            // password account, but remove its password, old sessions, and links.
            db.exec('BEGIN IMMEDIATE');
            try {
              db.prepare(
                `UPDATE users
                 SET google_sub = ?, email_verified = 1, password_hash = NULL,
                     token_version = token_version + 1, phone = ?, phone_norm = ?, name = ?
                 WHERE id = ?`,
              ).run(payload.sub, validPhone, validPhone, name, user.id);
              db.prepare('UPDATE email_tokens SET used_at = ? WHERE user_id = ? AND used_at IS NULL').run(
                nowMs(),
                user.id,
              );
              db.exec('COMMIT');
            } catch (error) {
              db.exec('ROLLBACK');
              throw error;
            }
            realtime.disconnectUser(user.id);
            user = db.prepare('SELECT * FROM users WHERE id = ?').get(user.id);
            realtime.directoryChanged(user.id);
            return res.json({ token: issueSession(user), user: publicUser(user) });
          }

          // Verified password account: link Google as a second sign-in method.
          const nextPhone = user.phone ? user.phone : validPhone;
          db.prepare('UPDATE users SET google_sub = ?, phone = ?, phone_norm = ? WHERE id = ?').run(
            payload.sub,
            nextPhone,
            nextPhone,
            user.id,
          );
          user = db.prepare('SELECT * FROM users WHERE id = ?').get(user.id);
          realtime.directoryChanged(user.id);
          return res.json({ token: issueSession(user), user: publicUser(user) });
        }
      }
      if (user) {
        if (validPhone && !user.phone) {
          db.prepare('UPDATE users SET phone = ?, phone_norm = ? WHERE id = ?').run(validPhone, validPhone, user.id);
          user = db.prepare('SELECT * FROM users WHERE id = ?').get(user.id);
        }
        return res.json({ token: issueSession(user), user: publicUser(user) });
      }

      if (desiredUsername === undefined || desiredUsername === null || desiredUsername === '') {
        const pendingToken = signToken(
          { typ: 'google_signup', sub: payload.sub, email, name, phone: validPhone },
          config.jwtSecret,
          GOOGLE_PENDING_MS,
        );
        return res.json({
          needsUsername: true,
          pendingToken,
          profile: { name, email, phone: validPhone },
        });
      }

      const username = normalizeUsername(desiredUsername);
      if (!isValidUsername(username)) {
        return fail(res, 400, 'INVALID_USERNAME', 'Username must be 3 to 20 letters, numbers, or underscores.');
      }
      if (db.prepare('SELECT 1 FROM users WHERE username_lower = ?').get(username.toLowerCase())) {
        return fail(res, 409, 'USERNAME_TAKEN', 'That username is already taken.');
      }
      const id = crypto.randomUUID();
      try {
        db.prepare(
          `INSERT INTO users (id, name, email, email_lower, phone, phone_norm, username, username_lower, google_sub, email_verified, created_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)`,
        ).run(id, name, email, email, validPhone, validPhone, username, username.toLowerCase(), payload.sub, nowMs());
      } catch (error) {
        if (String(error.message).includes('username_lower')) {
          return fail(res, 409, 'USERNAME_TAKEN', 'That username is already taken.');
        }
        if (String(error.message).includes('email_lower')) {
          return fail(res, 409, 'EMAIL_TAKEN', 'An account with this email already exists.');
        }
        throw error;
      }
      user = db.prepare('SELECT * FROM users WHERE id = ?').get(id);
      return res.status(201).json({ token: issueSession(user), user: publicUser(user) });
    }),
  );

  app.post('/api/auth/google/complete', (req, res) => {
    if (!config.googleClientId) {
      return fail(res, 503, 'GOOGLE_NOT_CONFIGURED', 'Google sign-in is not set up on the server yet.');
    }
    const body = req.body || {};
    let pending;
    try {
      pending = verifyToken(String(body.pendingToken || ''), config.jwtSecret);
    } catch {
      return fail(res, 400, 'GOOGLE_SESSION_EXPIRED', 'Google sign-up timed out. Tap Continue with Google again.');
    }
    if (pending.typ !== 'google_signup') return fail(res, 400, 'GOOGLE_SESSION_EXPIRED', 'Google sign-up timed out.');
    const username = normalizeUsername(body.username);
    if (!isValidUsername(username)) {
      return fail(res, 400, 'INVALID_USERNAME', 'Username must be 3 to 20 letters, numbers, or underscores.');
    }
    if (db.prepare('SELECT 1 FROM users WHERE google_sub = ?').get(pending.sub)) {
      return fail(res, 409, 'GOOGLE_ALREADY_USED', 'This Google account is already registered. Sign in again.');
    }
    if (db.prepare('SELECT 1 FROM users WHERE username_lower = ?').get(username.toLowerCase())) {
      return fail(res, 409, 'USERNAME_TAKEN', 'That username is already taken.');
    }
    const email = normalizeEmail(pending.email);
    if (db.prepare('SELECT 1 FROM users WHERE email_lower = ?').get(email)) {
      return fail(res, 409, 'EMAIL_TAKEN', 'An account with this email already exists. Sign in with Google again to link it.');
    }
    const phone = isValidPhone(pending.phone) ? normalizePhone(pending.phone) : '';
    const id = crypto.randomUUID();
    try {
      db.prepare(
        `INSERT INTO users (id, name, email, email_lower, phone, phone_norm, username, username_lower, google_sub, email_verified, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)`,
      ).run(id, pending.name, email, email, phone, phone, username, username.toLowerCase(), pending.sub, nowMs());
    } catch (error) {
      if (String(error.message).includes('username_lower')) {
        return fail(res, 409, 'USERNAME_TAKEN', 'That username is already taken.');
      }
      if (String(error.message).includes('email_lower')) {
        return fail(res, 409, 'EMAIL_TAKEN', 'An account with this email already exists.');
      }
      throw error;
    }
    const user = db.prepare('SELECT * FROM users WHERE id = ?').get(id);
    return res.status(201).json({ token: issueSession(user), user: publicUser(user) });
  });

  app.post('/api/auth/verify-email', (req, res) => {
    const result = consumeEmailToken(String((req.body || {}).token || ''));
    if (!result.ok) return fail(res, 400, 'INVALID_TOKEN', result.error);
    return res.json({ ok: true, kind: result.kind, user: publicUser(result.user) });
  });

  // Email links open a page with a Confirm button. A GET request never changes state.
  app.get('/verify-email', (req, res) => {
    const raw = String(req.query.token || '');
    const checked = inspectEmailToken(raw);
    if (!checked.ok) {
      return res.status(400).type('html').send(htmlPage('Link not valid', checked.error, false));
    }
    const title = checked.kind === 'change_email' ? 'Confirm your new email' : 'Confirm your email';
    const message =
      checked.kind === 'change_email'
        ? 'Tap the button below to make this address your Walkie email.'
        : 'Tap the button below to confirm this address for your Walkie account.';
    return res.status(200).type('html').send(htmlPage(title, message, true, { label: 'Confirm email', token: raw }));
  });

  app.post('/verify-email', (req, res) => {
    const result = consumeEmailToken(String((req.body || {}).token || ''));
    if (!result.ok) {
      return res.status(400).type('html').send(htmlPage('Link not valid', result.error, false));
    }
    const title = result.kind === 'change_email' ? 'Email changed' : 'Email confirmed';
    const message =
      result.kind === 'change_email'
        ? `Your Walkie email is now ${result.newEmail}. Return to the app and refresh your profile.`
        : 'Your email is confirmed. Return to the Walkie app to sign in or continue.';
    return res.status(200).type('html').send(htmlPage(title, message, true));
  });

  app.get('/api/auth/me', requireAuth, (req, res) => {
    res.json({ user: publicUser(req.user) });
  });

  app.post(
    '/api/auth/resend-verification',
    requireAuth,
    asyncRoute(async (req, res) => {
      if (req.user.email_verified) return fail(res, 400, 'ALREADY_VERIFIED', 'Your email is already confirmed.');
      if (config.production && !mailer.configured) return emailUnavailable(res);
      const wait = limiters.resend.blockedFor(req.user.id);
      if (wait) return tooMany(res, wait);
      limiters.resend.record(req.user.id);
      const raw = createEmailToken(req.user.id, 'verify');
      const result = await sendVerificationEmail(req.user, raw, requestBase(req));
      const response = { emailSent: result.sent };
      return res.json(includeDevToken(response, raw));
    }),
  );

  // ---------------------------------------------------------------------------
  // Profile routes (work before email is confirmed)
  // ---------------------------------------------------------------------------

  app.post(
    '/api/profile/email',
    requireAuth,
    asyncRoute(async (req, res) => {
      if (config.production && !mailer.configured) return emailUnavailable(res);
      const body = req.body || {};
      const newEmail = normalizeEmail(body.newEmail);
      if (!isValidEmail(newEmail)) return fail(res, 400, 'INVALID_EMAIL', 'Enter a valid email address.');
      if (newEmail === req.user.email_lower) return fail(res, 400, 'SAME_EMAIL', 'That is already your email.');
      if (req.user.password_hash) {
        const wait = limiters.passwordFailures.blockedFor(req.user.id);
        if (wait) return tooMany(res, wait);
        const passwordOk = await verifyPassword(String(body.password || ''), req.user.password_hash);
        if (!passwordOk) {
          limiters.passwordFailures.record(req.user.id);
          return fail(res, 400, 'INVALID_PASSWORD', 'Current password is not correct.');
        }
        limiters.passwordFailures.clear(req.user.id);
      }
      if (db.prepare('SELECT 1 FROM users WHERE email_lower = ? AND id <> ?').get(newEmail, req.user.id)) {
        return fail(res, 409, 'EMAIL_TAKEN', 'An account with this email already exists.');
      }
      const wait = limiters.emailChange.blockedFor(req.user.id);
      if (wait) return tooMany(res, wait);
      limiters.emailChange.record(req.user.id);
      const raw = createEmailToken(req.user.id, 'change_email', newEmail, EMAIL_CHANGE_MS);
      const result = await sendEmailChange(req.user, newEmail, raw, requestBase(req));
      const response = { emailSent: result.sent, pendingEmail: newEmail };
      return res.json(includeDevToken(response, raw));
    }),
  );

  app.put('/api/profile/phone', requireAuth, (req, res) => {
    const phone = normalizePhone(String((req.body || {}).phone || ''));
    if (!isValidPhone(phone)) return fail(res, 400, 'INVALID_PHONE', 'Enter a valid phone number.');
    db.prepare('UPDATE users SET phone = ?, phone_norm = ? WHERE id = ?').run(phone, phone, req.user.id);
    const fresh = db.prepare('SELECT * FROM users WHERE id = ?').get(req.user.id);
    res.json({ user: publicUser(fresh) });
  });

  app.post(
    '/api/profile/password',
    requireAuth,
    asyncRoute(async (req, res) => {
      const body = req.body || {};
      const newPassword = String(body.newPassword || '');
      const confirmPassword = String(body.confirmPassword || '');
      const currentPassword = String(body.currentPassword || '');
      const wasSet = !req.user.password_hash;
      if (req.user.password_hash) {
        const wait = limiters.passwordFailures.blockedFor(req.user.id);
        if (wait) return tooMany(res, wait);
        const currentOk = await verifyPassword(currentPassword, req.user.password_hash);
        if (!currentOk) {
          limiters.passwordFailures.record(req.user.id);
          return fail(res, 400, 'INVALID_PASSWORD', 'Current password is not correct.');
        }
        limiters.passwordFailures.clear(req.user.id);
      }
      if (newPassword.length < 8) return fail(res, 400, 'WEAK_PASSWORD', 'New password must be at least 8 characters.');
      if (newPassword.length > 128) return fail(res, 400, 'WEAK_PASSWORD', 'New password is too long.');
      if (newPassword !== confirmPassword) return fail(res, 400, 'PASSWORD_MISMATCH', 'New passwords do not match.');

      const passwordHash = await hashPassword(newPassword);
      db.prepare('UPDATE users SET password_hash = ?, token_version = token_version + 1 WHERE id = ?').run(
        passwordHash,
        req.user.id,
      );
      const fresh = db.prepare('SELECT * FROM users WHERE id = ?').get(req.user.id);
      // Revoke old sessions and live sockets before sending the notice email.
      realtime.disconnectUser(req.user.id);
      const notice = await sendPasswordNotice(fresh, wasSet);
      return res.json({
        token: issueSession(fresh),
        user: publicUser(fresh),
        noticeEmailSent: notice.sent,
      });
    }),
  );

  // ---------------------------------------------------------------------------
  // Directory, friends, blocks (confirmed email required)
  // ---------------------------------------------------------------------------

  app.get('/api/users/search', requireAuth, requireVerified, (req, res) => {
    const raw = String(req.query.q || '').trim().slice(0, 100);
    if (raw.length < 2) return res.json({ users: [] });
    const q = raw.toLowerCase();
    const usernameQ = q.startsWith('@') ? q.slice(1) : q;
    const likeUsername = `%${escapeLike(usernameQ)}%`;
    const likeEmail = `%${escapeLike(q)}%`;
    const phoneQ = raw.startsWith('@') ? '' : normalizePhone(raw);
    const phoneOk = phoneQ.length >= 2 && /^\+?\d+$/.test(phoneQ) && phoneQ.replace('+', '').length >= 2;
    const likePhone = `%${escapeLike(phoneQ)}%`;
    const rows = db
      .prepare(
        `SELECT u.id, u.username, u.name,
                EXISTS (SELECT 1 FROM friendships f WHERE f.user_id = ? AND f.friend_id = u.id) AS is_friend
         FROM users u
         WHERE u.id <> ?
           AND u.email_verified = 1
           AND NOT EXISTS (
             SELECT 1 FROM blocks b
             WHERE (b.blocker_id = ? AND b.blocked_id = u.id) OR (b.blocker_id = u.id AND b.blocked_id = ?)
           )
           AND (
             u.username_lower LIKE ? ESCAPE '\\'
             OR u.email_lower LIKE ? ESCAPE '\\'
             OR (? = 1 AND u.phone_norm LIKE ? ESCAPE '\\')
           )
         ORDER BY CASE
           WHEN u.username_lower = ? OR u.email_lower = ? OR (? = 1 AND u.phone_norm = ?) THEN 0
           ELSE 1
         END, u.username_lower
         LIMIT 20`,
      )
      .all(
        req.user.id,
        req.user.id,
        req.user.id,
        req.user.id,
        likeUsername,
        likeEmail,
        phoneOk ? 1 : 0,
        likePhone,
        usernameQ,
        q,
        phoneOk ? 1 : 0,
        phoneQ,
      );
    res.json({
      users: rows.map((row) => ({
        id: row.id,
        username: row.username,
        name: row.name,
        online: realtime.isOnline(row.id),
        status: realtime.statusOf(row.id),
        isFriend: Boolean(row.is_friend) && isAllowedPair(req.user.id, row.id),
      })),
    });
  });

  app.get('/api/contacts', requireAuth, requireVerified, (req, res) => {
    const friendRows = db
      .prepare(
        `SELECT u.id, u.username, u.name
         FROM friendships f
         JOIN users u ON u.id = f.friend_id
         WHERE f.user_id = ?
           AND u.email_verified = 1
           AND NOT EXISTS (
             SELECT 1 FROM blocks b
             WHERE (b.blocker_id = ? AND b.blocked_id = u.id) OR (b.blocker_id = u.id AND b.blocked_id = ?)
           )
         ORDER BY u.username_lower`,
      )
      .all(req.user.id, req.user.id, req.user.id);

    const recentRows = db
      .prepare(
        `SELECT u.id, u.username, u.name, r.last_at
         FROM recent_contacts r
         JOIN users u ON u.id = r.other_id
         WHERE r.owner_id = ?
           AND u.email_verified = 1
           AND NOT EXISTS (SELECT 1 FROM friendships f WHERE f.user_id = ? AND f.friend_id = u.id)
           AND NOT EXISTS (
             SELECT 1 FROM blocks b
             WHERE (b.blocker_id = ? AND b.blocked_id = u.id) OR (b.blocker_id = u.id AND b.blocked_id = ?)
           )
         ORDER BY r.last_at DESC
         LIMIT 50`,
      )
      .all(req.user.id, req.user.id, req.user.id, req.user.id);

    const friends = friendRows
      .map((row) => summary(row, realtime.isOnline(row.id), realtime.statusOf(row.id)))
      .sort((a, b) => Number(b.online) - Number(a.online) || a.username.localeCompare(b.username));
    const recent = recentRows.map((row) => ({
      ...summary(row, realtime.isOnline(row.id), realtime.statusOf(row.id)),
      lastAt: row.last_at,
    }));
    res.json({ friends, recent });
  });

  function visibleTarget(id, viewerId, requireVerified = true) {
    if (!id || id === viewerId) return null;
    const target = db.prepare('SELECT * FROM users WHERE id = ?').get(id);
    if (!target) return null;
    if (requireVerified && !target.email_verified) return null;
    if (!isAllowedPair(viewerId, id)) return null;
    return target;
  }

  app.post('/api/friends/:id', requireAuth, requireVerified, (req, res) => {
    const target = visibleTarget(req.params.id, req.user.id);
    if (!target) return fail(res, 404, 'USER_NOT_FOUND', 'User is not available.');
    const now = nowMs();
    const insert = db.prepare('INSERT OR IGNORE INTO friendships (user_id, friend_id, created_at) VALUES (?, ?, ?)');
    insert.run(req.user.id, target.id, now);
    insert.run(target.id, req.user.id, now);
    realtime.directoryChanged(req.user.id, target.id);
    res.json({ friend: summary(target, realtime.isOnline(target.id), realtime.statusOf(target.id)) });
  });

  app.delete('/api/friends/:id', requireAuth, requireVerified, (req, res) => {
    const targetId = req.params.id;
    db.prepare(
      `DELETE FROM friendships
       WHERE (user_id = ? AND friend_id = ?) OR (user_id = ? AND friend_id = ?)`,
    ).run(req.user.id, targetId, targetId, req.user.id);
    realtime.directoryChanged(req.user.id, targetId);
    res.json({ ok: true });
  });

  app.post('/api/blocks/:id', requireAuth, requireVerified, (req, res) => {
    const targetId = req.params.id;
    if (!targetId || targetId === req.user.id) return fail(res, 400, 'INVALID_USER', 'You cannot block yourself.');
    const target = db.prepare('SELECT id FROM users WHERE id = ?').get(targetId);
    if (!target) return fail(res, 404, 'USER_NOT_FOUND', 'User not found.');
    const now = nowMs();
    db.exec('BEGIN IMMEDIATE');
    try {
      db.prepare('INSERT OR IGNORE INTO blocks (blocker_id, blocked_id, created_at) VALUES (?, ?, ?)').run(
        req.user.id,
        targetId,
        now,
      );
      db.prepare(
        `DELETE FROM friendships WHERE (user_id = ? AND friend_id = ?) OR (user_id = ? AND friend_id = ?)`,
      ).run(req.user.id, targetId, targetId, req.user.id);
      db.prepare(
        `DELETE FROM recent_contacts WHERE (owner_id = ? AND other_id = ?) OR (owner_id = ? AND other_id = ?)`,
      ).run(req.user.id, targetId, targetId, req.user.id);
      db.exec('COMMIT');
    } catch (error) {
      db.exec('ROLLBACK');
      throw error;
    }
    realtime.enforceBlock(req.user.id, targetId);
    realtime.directoryChanged(req.user.id, targetId);
    realtime.refreshPresence(req.user.id);
    realtime.refreshPresence(targetId);
    res.json({ ok: true });
  });

  app.delete('/api/blocks/:id', requireAuth, requireVerified, (req, res) => {
    db.prepare('DELETE FROM blocks WHERE blocker_id = ? AND blocked_id = ?').run(req.user.id, req.params.id);
    realtime.directoryChanged(req.user.id, req.params.id);
    res.json({ ok: true });
  });

  app.get('/api/blocks', requireAuth, requireVerified, (req, res) => {
    const rows = db
      .prepare(
        `SELECT u.id, u.username, u.name
         FROM blocks b JOIN users u ON u.id = b.blocked_id
         WHERE b.blocker_id = ? ORDER BY b.created_at DESC`,
      )
      .all(req.user.id);
    res.json({
      users: rows.map((row) => ({
        id: row.id,
        username: row.username,
        name: row.name,
        online: realtime.isOnline(row.id),
        status: realtime.statusOf(row.id),
      })),
    });
  });

  // ---------------------------------------------------------------------------
  // Groups (confirmed email required)
  // ---------------------------------------------------------------------------

  function groupForViewer(groupId, viewerId) {
    const group = db.prepare('SELECT id, name, owner_id FROM groups WHERE id = ?').get(groupId);
    if (!group) return null;
    const rows = db
      .prepare(
        `SELECT u.id, u.username, u.name
         FROM group_members m JOIN users u ON u.id = m.user_id
         WHERE m.group_id = ? AND m.user_id <> ? AND u.email_verified = 1
         ORDER BY u.username_lower`,
      )
      .all(groupId, viewerId);
    return {
      id: group.id,
      name: group.name,
      isOwner: group.owner_id === viewerId,
      members: rows
        .filter((row) => isAllowedPair(viewerId, row.id))
        .map((row) => summary(row, realtime.isOnline(row.id), realtime.statusOf(row.id))),
    };
  }

  function parseGroupBody(body, ownerId) {
    const rawName = String((body || {}).name || '').trim().replace(/\s+/g, ' ');
    if (rawName.length < 1 || rawName.length > 50) {
      return { error: 'Group name must be 1 to 50 characters.' };
    }
    const rawIds = (body || {}).memberIds;
    if (rawIds !== undefined && !Array.isArray(rawIds)) {
      return { error: 'Choose the friends to add.' };
    }
    const ids = [...new Set((rawIds || []).map((value) => String(value || '')).filter((id) => id && id !== ownerId))];
    const friendCheck = db.prepare(
      `SELECT u.id FROM friendships f JOIN users u ON u.id = f.friend_id
       WHERE f.user_id = ? AND f.friend_id = ? AND u.email_verified = 1`,
    );
    for (const id of ids) {
      if (!friendCheck.get(ownerId, id) || !isAllowedPair(ownerId, id)) {
        return { error: 'Add only your friends to a group.' };
      }
    }
    return { name: rawName, ids };
  }

  app.get('/api/groups', requireAuth, requireVerified, (req, res) => {
    const rows = db
      .prepare(
        `SELECT g.id FROM groups g JOIN group_members m ON m.group_id = g.id
         WHERE m.user_id = ? ORDER BY g.created_at ASC, g.name COLLATE NOCASE`,
      )
      .all(req.user.id);
    const groups = rows.map((row) => groupForViewer(row.id, req.user.id)).filter(Boolean);
    res.json({ groups });
  });

  app.post('/api/groups', requireAuth, requireVerified, (req, res) => {
    const parsed = parseGroupBody(req.body, req.user.id);
    if (parsed.error) return fail(res, 400, 'INVALID_GROUP', parsed.error);
    const id = crypto.randomUUID();
    const now = nowMs();
    db.exec('BEGIN IMMEDIATE');
    try {
      db.prepare('INSERT INTO groups (id, name, owner_id, created_at) VALUES (?, ?, ?, ?)').run(
        id,
        parsed.name,
        req.user.id,
        now,
      );
      const insert = db.prepare(
        'INSERT OR IGNORE INTO group_members (group_id, user_id, created_at) VALUES (?, ?, ?)',
      );
      insert.run(id, req.user.id, now);
      for (const memberId of parsed.ids) insert.run(id, memberId, now);
      db.exec('COMMIT');
    } catch (error) {
      db.exec('ROLLBACK');
      throw error;
    }
    realtime.groupsChanged(req.user.id, ...parsed.ids);
    res.status(201).json({ group: groupForViewer(id, req.user.id) });
  });

  app.put('/api/groups/:id', requireAuth, requireVerified, (req, res) => {
    const group = db.prepare('SELECT * FROM groups WHERE id = ?').get(req.params.id);
    if (!group) return fail(res, 404, 'GROUP_NOT_FOUND', 'Group not found.');
    if (group.owner_id !== req.user.id) return fail(res, 403, 'NOT_OWNER', 'Only the group owner can change it.');
    const parsed = parseGroupBody(req.body, req.user.id);
    if (parsed.error) return fail(res, 400, 'INVALID_GROUP', parsed.error);
    const oldMembers = db
      .prepare('SELECT user_id FROM group_members WHERE group_id = ?')
      .all(group.id)
      .map((row) => row.user_id);
    const now = nowMs();
    db.exec('BEGIN IMMEDIATE');
    try {
      db.prepare('UPDATE groups SET name = ? WHERE id = ?').run(parsed.name, group.id);
      db.prepare('DELETE FROM group_members WHERE group_id = ?').run(group.id);
      const insert = db.prepare(
        'INSERT OR IGNORE INTO group_members (group_id, user_id, created_at) VALUES (?, ?, ?)',
      );
      insert.run(group.id, req.user.id, now);
      for (const memberId of parsed.ids) insert.run(group.id, memberId, now);
      db.exec('COMMIT');
    } catch (error) {
      db.exec('ROLLBACK');
      throw error;
    }
    realtime.groupsChanged(...oldMembers, req.user.id, ...parsed.ids);
    res.json({ group: groupForViewer(group.id, req.user.id) });
  });

  app.delete('/api/groups/:id', requireAuth, requireVerified, (req, res) => {
    const group = db.prepare('SELECT * FROM groups WHERE id = ?').get(req.params.id);
    if (!group) return fail(res, 404, 'GROUP_NOT_FOUND', 'Group not found.');
    if (group.owner_id !== req.user.id) return fail(res, 403, 'NOT_OWNER', 'Only the group owner can change it.');
    const members = db
      .prepare('SELECT user_id FROM group_members WHERE group_id = ?')
      .all(group.id)
      .map((row) => row.user_id);
    db.prepare('DELETE FROM groups WHERE id = ?').run(group.id);
    realtime.groupsChanged(...members);
    res.json({ ok: true });
  });

  app.use('/api', (_req, res) => fail(res, 404, 'NOT_FOUND', 'Not found.'));

  // JSON and unexpected error handler. Async routes pass errors here through asyncRoute.
  app.use((error, _req, res, _next) => {
    if (error?.type === 'entity.parse.failed') {
      return fail(res, 400, 'BAD_JSON', 'Request body is not valid JSON.');
    }
    if (error?.type === 'entity.too.large') {
      return fail(res, 413, 'TOO_LARGE', 'Request is too large.');
    }
    logger.error(`[http:error] ${error.stack || error.message}`);
    return fail(res, 500, 'SERVER_ERROR', 'Something went wrong on the server.');
  });

  return { app, realtime };
}
