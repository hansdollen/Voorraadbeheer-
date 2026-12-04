// implements: [AC58, T24] — serveert de gebouwde SPA en stuurt /api door naar de backend (zelfde origin, dus cookies en CSRF zoals in productie)
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';

const root = path.resolve(process.argv[2] ?? 'dist');
const port = Number(process.env.E2E_WEB_PORT ?? 4300);
const backend = new URL(process.env.E2E_BACKEND ?? 'http://127.0.0.1:8080');
const types = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.ico': 'image/x-icon', '.json': 'application/json', '.svg': 'image/svg+xml', '.woff2': 'font/woff2' };
// zelfde beleid als de productie-index: geen inline; img/frame alleen de bestandsorigin
const csp = `default-src 'self'; img-src 'self' data: blob: ${process.env.VOORRAAD_FILE_ORIGIN ?? ''}; frame-src ${process.env.VOORRAAD_FILE_ORIGIN ?? "'none'"}; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'`;

http.createServer((req, res) => {
  if (req.url?.startsWith('/api') || req.url?.startsWith('/actuator')) {
    const up = http.request({ host: backend.hostname, port: backend.port, path: req.url, method: req.method, headers: { ...req.headers, host: backend.host } }, (r) => {
      res.writeHead(r.statusCode ?? 502, r.headers);
      r.pipe(res);
    });
    up.on('error', () => { res.writeHead(502); res.end('backend onbereikbaar'); });
    req.pipe(up);
    return;
  }
  const clean = decodeURIComponent((req.url ?? '/').split('?')[0]);
  let file = path.join(root, clean);
  if (!file.startsWith(root) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) file = path.join(root, 'index.html');
  res.writeHead(200, { 'Content-Type': types[path.extname(file)] ?? 'application/octet-stream', 'Content-Security-Policy': csp });
  fs.createReadStream(file).pipe(res);
}).listen(port, '127.0.0.1', () => console.log(`web op ${port}`));
