// Serves only the Walkie debug APK for phone download.
// Run: node apk-server.mjs
// Port: PORT (default 8090). Binds 0.0.0.0 so a preview proxy can reach it.
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.dirname(fileURLToPath(import.meta.url));
const APK_PATH = path.join(ROOT, 'dist', 'Walkie-debug.apk');
const APK_NAME = 'Walkie-debug.apk';
const PORT = Number(process.env.PORT || 8090);
const HOST = '0.0.0.0';

const stat = fs.statSync(APK_PATH);
if (!stat.isFile() || stat.size === 0) {
  throw new Error(`APK not found or empty: ${APK_PATH}`);
}

function baseHeaders(size) {
  return {
    'Content-Type': 'application/vnd.android.package-archive',
    'Content-Disposition': `attachment; filename="${APK_NAME}"`,
    'Content-Length': String(size),
    'Accept-Ranges': 'bytes',
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
  };
}

const server = http.createServer((req, res) => {
  const pathname = new URL(req.url, 'http://localhost').pathname;

  if (pathname === '/') {
    res.writeHead(302, { Location: `/${APK_NAME}`, 'Cache-Control': 'no-store' });
    res.end();
    return;
  }
  if (pathname !== `/${APK_NAME}`) {
    res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('Not found\n');
    return;
  }
  if (req.method !== 'GET' && req.method !== 'HEAD') {
    res.writeHead(405, { Allow: 'GET, HEAD', 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('Method not allowed\n');
    return;
  }

  let start = 0;
  let end = stat.size - 1;
  let status = 200;
  const range = req.headers.range;
  if (range) {
    const match = /^bytes=(\d*)-(\d*)$/.exec(String(range).trim());
    if (!match || (match[1] === '' && match[2] === '')) {
      res.writeHead(416, { 'Content-Range': `bytes */${stat.size}` });
      res.end();
      return;
    }
    if (match[1] === '') {
      start = Math.max(0, stat.size - Number(match[2]));
    } else {
      start = Number(match[1]);
      if (match[2] !== '') end = Math.min(Number(match[2]), stat.size - 1);
    }
    if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start > end || start >= stat.size) {
      res.writeHead(416, { 'Content-Range': `bytes */${stat.size}` });
      res.end();
      return;
    }
    status = 206;
  }

  const headers = baseHeaders(end - start + 1);
  if (status === 206) headers['Content-Range'] = `bytes ${start}-${end}/${stat.size}`;
  res.writeHead(status, headers);
  if (req.method === 'HEAD') {
    res.end();
    return;
  }
  const stream = fs.createReadStream(APK_PATH, { start, end });
  stream.on('error', () => res.destroy());
  res.on('close', () => stream.destroy());
  stream.pipe(res);
});

server.listen(PORT, HOST, () => {
  console.log(`Serving ${APK_PATH} (${stat.size} bytes) at http://${HOST}:${PORT}/${APK_NAME}`);
});
