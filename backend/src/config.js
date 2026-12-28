import path from 'node:path';

function positiveNumber(value, fallback) {
  const number = Number(value);
  return Number.isFinite(number) && number > 0 ? number : fallback;
}

function parsePublicUrl(raw) {
  const value = String(raw || '').trim();
  if (!value) return '';
  let url;
  try {
    url = new URL(value);
  } catch {
    throw new Error('PUBLIC_URL must be a valid http(s) URL');
  }
  if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash) {
    throw new Error('PUBLIC_URL must be a valid http(s) URL without a query or login');
  }
  if (url.pathname !== '/' && url.pathname !== '') {
    throw new Error('PUBLIC_URL must be the server origin, without a path');
  }
  return url.origin;
}

export function loadConfig(env = process.env) {
  const production = env.NODE_ENV === 'production';
  const port = positiveNumber(env.PORT, 8080);
  const dataDir = env.DATA_DIR || path.resolve(process.cwd(), 'data');
  const dbPath = env.DATABASE_PATH || path.join(dataDir, 'walkie.db');
  const publicUrl = parsePublicUrl(env.PUBLIC_URL || env.RENDER_EXTERNAL_URL);
  if (production && !publicUrl) {
    throw new Error('PUBLIC_URL is required when NODE_ENV=production (Render sets RENDER_EXTERNAL_URL automatically)');
  }
  const jwtSecret = env.JWT_SECRET || (production ? '' : 'walkie-local-dev-secret-change-me');
  if (!jwtSecret) {
    throw new Error('JWT_SECRET is required when NODE_ENV=production');
  }

  const googleClientId = String(env.GOOGLE_CLIENT_ID || '').trim();
  const mailFrom = String(env.MAIL_FROM || env.SMTP_USER || '').trim();
  const resendApiKey = String(env.RESEND_API_KEY || '').trim();
  const smtp = {
    host: String(env.SMTP_HOST || '').trim(),
    port: positiveNumber(env.SMTP_PORT, 465),
    secure: String(env.SMTP_SECURE || 'true').toLowerCase() !== 'false',
    user: String(env.SMTP_USER || '').trim(),
    pass: String(env.SMTP_PASS || ''),
  };
  const emailConfigured = Boolean(mailFrom && (resendApiKey || (smtp.host && smtp.user && smtp.pass)));

  return {
    production,
    port,
    dataDir,
    dbPath,
    publicUrl,
    jwtSecret,
    googleClientId,
    resendApiKey,
    smtp,
    mailFrom,
    emailConfigured,
    maxPttCallMs: positiveNumber(env.MAX_PTT_CALL_MS, 10 * 60 * 1000),
  };
}
