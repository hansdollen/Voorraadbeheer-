// implements: [TH11, T20] — gebouwde index.html moet werken onder CSP zonder unsafe-inline: geen inline <script>/<style> en geen on*-attributen
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

const html = readFileSync(join(process.argv[2] ?? 'dist', 'index.html'), 'utf8');
const problems = [];
for (const m of html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script>/gi)) if (!/\bsrc=/.test(m[1]) || m[2].trim()) problems.push('inline <script>');
if (/<style\b/i.test(html)) problems.push('inline <style> (inlineCritical uit laten)');
if (/\son[a-z]+\s*=/i.test(html)) problems.push('event-handler-attribuut (on...=)');
if (/\sstyle\s*=/i.test(html)) problems.push('style-attribuut');
if (problems.length) { console.error('CSP-schending in index.html: ' + [...new Set(problems)].join(', ')); process.exit(1); }
console.log('index.html CSP-veilig');
