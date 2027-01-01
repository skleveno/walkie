// Serves the Walkie debug APK for phone download, with a small landing page.
const LANDING_PAGE = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Download Walkie for Android</title>
<style>
  * { box-sizing: border-box; }
  body { margin: 0; padding: 24px 18px; background: #0b0d0c; color: #eff2ed; font: 16px/1.5 Arial, Helvetica, sans-serif; }
  main { max-width: 460px; margin: 0 auto; }
  .brand { color: #19c37d; font-size: 28px; font-weight: 900; letter-spacing: 6px; margin: 8px 0 2px; }
  .tag { color: #8c968f; font-size: 11px; letter-spacing: 2px; margin: 0 0 24px; }
  .card { background: #141816; border: 1px solid #2a332e; border-radius: 16px; padding: 22px; }
  h1 { font-size: 22px; margin: 0 0 8px; }
  p { margin: 0 0 14px; color: #cbd2cc; }
  .button { display: block; background: #19c37d; color: #06110c; font-weight: 800; font-size: 17px; text-align: center; text-decoration: none; padding: 16px; border-radius: 12px; margin: 18px 0 8px; }
  .size { text-align: center; color: #8c968f; font-size: 12px; margin: 0 0 18px; }
  ol { margin: 8px 0 0; padding-left: 22px; color: #cbd2cc; }
  li { margin-bottom: 8px; }
  .small { color: #8c968f; font-size: 12px; margin-top: 18px; }
</style>
</head>
<body>
<main>
  <div class="brand">WALKIE</div>
  <p class="tag">PUSH. TALK. DONE.</p>
  <div class="card">
    <h1>Download Walkie</h1>
    <p>Push-to-talk walkie talkie for Android 8.0 and newer.</p>
    <a class="button" href="/Walkie-debug.apk" download="Walkie-debug.apk">Download Walkie APK</a>
    <p class="size">Walkie-debug.apk · about 11 MB</p>
    <ol>
      <li>Tap <strong>Download Walkie APK</strong>.</li>
      <li>Allow installs from your browser when Android asks.</li>
      <li>Open the downloaded file and tap <strong>Install</strong>.</li>
      <li>Open Walkie, tap <strong>Server settings</strong>, and enter your server address.</li>
      <li>Allow microphone and notifications. For talks while the phone is locked, open <strong>Settings</strong> in the menu and allow Unrestricted battery and Display over other apps.</li>
    </ol>
    <p class="small">This is a debug build, not a Play Store app. If Play Protect asks, tap Install anyway. If nothing seems to happen, check your browser Downloads list for Walkie-debug.apk.</p>
    <p class="small">Source files for GitHub: <a href="/Walkie-source.zip" download="Walkie-source.zip" style="color:#19c37d;font-weight:700">Download Walkie-source.zip</a></p>
  </div>
</main>
</body>
</html>`;

export default {
  async fetch(request, env) {
    const url = new URL(request.url);

    if (url.pathname === '/') {
      return new Response(LANDING_PAGE, {
        status: 200,
        headers: {
          'Content-Type': 'text/html; charset=utf-8',
          'Cache-Control': 'no-store',
          'X-Content-Type-Options': 'nosniff',
          'X-Frame-Options': 'DENY',
          'Referrer-Policy': 'no-referrer',
        },
      });
    }
    const files = {
      '/Walkie-debug.apk': {
        type: 'application/vnd.android.package-archive',
        name: 'Walkie-debug.apk',
      },
      '/Walkie-source.zip': {
        type: 'application/zip',
        name: 'Walkie-source.zip',
      },
    };
    const file = files[url.pathname];
    if (!file) {
      return new Response('Not found\n', {
        status: 404,
        headers: { 'Content-Type': 'text/plain; charset=utf-8' },
      });
    }
    if (request.method !== 'GET' && request.method !== 'HEAD') {
      return new Response('Method not allowed\n', {
        status: 405,
        headers: { Allow: 'GET, HEAD', 'Content-Type': 'text/plain; charset=utf-8' },
      });
    }

    const asset = await env.ASSETS.fetch(new Request(new URL(url.pathname, url), request));
    if (!asset.ok) return asset;

    const headers = new Headers(asset.headers);
    headers.set('Content-Type', file.type);
    headers.set('Content-Disposition', `attachment; filename="${file.name}"`);
    headers.set('Cache-Control', 'no-store');
    headers.set('X-Content-Type-Options', 'nosniff');
    return new Response(request.method === 'HEAD' ? null : asset.body, {
      status: asset.status,
      headers,
    });
  },
};
