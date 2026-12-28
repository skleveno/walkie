import http from 'node:http';
import { loadConfig } from './config.js';
import { openDatabase } from './db.js';
import { createMailer } from './mail.js';
import { createWalkieApp } from './app.js';

const config = loadConfig();
const db = openDatabase(config.dbPath);
const mailer = createMailer(config);
const { app, realtime } = createWalkieApp({ config, db, mailer });

const server = http.createServer(app);
realtime.attach(server);

server.listen(config.port, '0.0.0.0', () => {
  console.log(`Walkie backend listening on port ${config.port}`);
  console.log(`Database: ${config.dbPath}`);
  console.log(`Email configured: ${mailer.configured ? 'yes' : config.production ? 'no (email sign-up is disabled in production)' : 'no (local in-app email confirmation is enabled)'}`);
  console.log(`Google sign-in configured: ${config.googleClientId ? 'yes' : 'no'}`);
});

let stopping = false;
function shutdown(signal) {
  if (stopping) return;
  stopping = true;
  console.log(`Received ${signal}; shutting down.`);
  realtime.close();
  server.close(() => {
    try {
      db.close();
    } catch {
      // ignore
    }
    process.exit(0);
  });
  setTimeout(() => process.exit(0), 4000).unref();
}
process.on('SIGTERM', () => shutdown('SIGTERM'));
process.on('SIGINT', () => shutdown('SIGINT'));
