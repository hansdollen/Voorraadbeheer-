// implements: [AC58, W6, T24] — minimale SMTP-ontvanger voor E2E (geen afhankelijkheden); mails uitleesbaar via HTTP
import net from 'node:net';
import http from 'node:http';

const smtpPort = Number(process.env.SMTP_SINK_PORT ?? 9125);
const httpPort = Number(process.env.SMTP_SINK_HTTP_PORT ?? 9126);
const mails = [];

net.createServer((sock) => {
  let buf = '';
  let data = false;
  let cur = { to: [], raw: '' };
  sock.write('220 sink ESMTP\r\n');
  sock.on('data', (d) => {
    buf += d.toString('utf8');
    for (;;) {
      if (data) {
        const end = buf.indexOf('\r\n.\r\n');
        if (end < 0) return;
        cur.raw = buf.slice(0, end);
        buf = buf.slice(end + 5);
        data = false;
        mails.push({ to: cur.to, raw: cur.raw, body: decode(cur.raw) });
        cur = { to: [], raw: '' };
        sock.write('250 ok\r\n');
        continue;
      }
      const nl = buf.indexOf('\r\n');
      if (nl < 0) return;
      const line = buf.slice(0, nl);
      buf = buf.slice(nl + 2);
      const cmd = line.toUpperCase();
      if (cmd.startsWith('EHLO')) sock.write('250-sink\r\n250 8BITMIME\r\n');
      else if (cmd.startsWith('HELO') || cmd.startsWith('MAIL') || cmd.startsWith('RSET') || cmd.startsWith('NOOP')) sock.write('250 ok\r\n');
      else if (cmd.startsWith('RCPT')) { cur.to.push(line.replace(/^RCPT TO:\s*<?([^>]*)>?.*$/i, '$1')); sock.write('250 ok\r\n'); }
      else if (cmd === 'DATA') { data = true; sock.write('354 go\r\n'); }
      else if (cmd === 'QUIT') { sock.write('221 bye\r\n'); sock.end(); }
      else sock.write('250 ok\r\n');
    }
  });
  sock.on('error', () => undefined);
}).listen(smtpPort, process.env.SMTP_SINK_HOST ?? '127.0.0.1', () => console.log(`smtp-sink op ${smtpPort}`));

function decode(raw) {
  const i = raw.indexOf('\r\n\r\n');
  const head = i >= 0 ? raw.slice(0, i) : '';
  let body = i >= 0 ? raw.slice(i + 4) : raw;
  if (/quoted-printable/i.test(head)) body = body.replace(/=\r\n/g, '').replace(/=([0-9A-F]{2})/g, (_, h) => String.fromCharCode(parseInt(h, 16)));
  return body;
}

http.createServer((req, res) => {
  const url = new URL(req.url, 'http://x');
  if (req.method === 'DELETE') mails.length = 0;
  res.writeHead(200, { 'Content-Type': 'application/json' });
  const to = url.searchParams.get('to');
  res.end(JSON.stringify(to ? mails.filter((m) => m.to.includes(to)) : mails));
}).listen(httpPort, process.env.SMTP_SINK_HOST ?? '127.0.0.1', () => console.log(`smtp-sink http op ${httpPort}`));
