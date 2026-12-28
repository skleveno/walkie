import nodemailer from 'nodemailer';

export function escapeHtml(value) {
  return String(value)
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
    .replaceAll("'", '&#39;');
}

export function createMailer(config, logger = console) {
  let transport = null;
  if (!config.resendApiKey && config.smtp.host) {
    transport = nodemailer.createTransport({
      host: config.smtp.host,
      port: config.smtp.port,
      secure: config.smtp.secure,
      auth: { user: config.smtp.user, pass: config.smtp.pass },
    });
  }

  return {
    configured: config.emailConfigured,

    async send({ to, subject, text, html }) {
      if (!config.emailConfigured) {
        logger.log(`[mail:not-configured] to=${to} subject=${JSON.stringify(subject)}`);
        return { sent: false, reason: 'not_configured' };
      }
      try {
        if (config.resendApiKey) {
          const response = await fetch('https://api.resend.com/emails', {
            method: 'POST',
            headers: {
              Authorization: `Bearer ${config.resendApiKey}`,
              'Content-Type': 'application/json',
            },
            body: JSON.stringify({
              from: config.mailFrom,
              to: [to],
              subject,
              text,
              html,
            }),
          });
          if (!response.ok) {
            const body = await response.text().catch(() => '');
            throw new Error(`Resend HTTP ${response.status}: ${body.slice(0, 300)}`);
          }
        } else {
          await transport.sendMail({
            from: config.mailFrom,
            to,
            subject,
            text,
            html,
          });
        }
        return { sent: true };
      } catch (error) {
        logger.error(`[mail:error] to=${to} subject=${JSON.stringify(subject)}: ${error.message}`);
        return { sent: false, reason: 'send_failed' };
      }
    },
  };
}

export function emailLayout(title, paragraphs, button) {
  const body = paragraphs.map((p) => `<p style="margin:0 0 14px;line-height:1.5">${escapeHtml(p)}</p>`).join('');
  const action = button
    ? `<p style="margin:22px 0"><a href="${escapeHtml(button.url)}" style="background:#19c37d;color:#07120d;text-decoration:none;font-weight:700;padding:12px 20px;border-radius:8px;display:inline-block">${escapeHtml(button.label)}</a></p>`
    : '';
  return `<!doctype html><html><body style="margin:0;background:#f1f2ee;padding:28px;font-family:Arial,Helvetica,sans-serif;color:#151515">
  <div style="max-width:520px;margin:0 auto;background:#ffffff;border:1px solid #d9dbd4;border-radius:12px;padding:28px">
    <div style="font-size:13px;letter-spacing:2px;font-weight:700;color:#158a5b;margin-bottom:14px">WALKIE</div>
    <h1 style="font-size:22px;margin:0 0 18px">${escapeHtml(title)}</h1>
    ${body}
    ${action}
    <p style="margin:22px 0 0;font-size:12px;color:#6b6f68;line-height:1.5">If you did not ask for this, you can ignore this email.</p>
  </div>
</body></html>`;
}
