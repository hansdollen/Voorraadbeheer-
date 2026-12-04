// implements: [AC53, T20] — CI: client opnieuw genereren uit openapi.json en vergelijken met de gecommitte client; verschil -> exit 1
import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, existsSync } from 'node:fs';
import { join } from 'node:path';

const committed = 'src/app/api/schema.ts';
if (!existsSync('openapi.json')) { console.error('openapi.json ontbreekt (wordt geschreven door OpenApiSnapshotTest)'); process.exit(1); }
if (!existsSync(committed)) { console.error(`${committed} ontbreekt: draai npm run api:gen`); process.exit(1); }
// binnen het project, zodat prettier dezelfde .prettierrc gebruikt als api:gen
mkdirSync('build/api-check', { recursive: true });
const out = join('build/api-check', 'schema.ts');
execFileSync('npx', ['openapi-typescript', 'openapi.json', '-o', out], { stdio: 'inherit' });
// via stdin met het echte pad: zelfde .prettierrc, en build/ staat in .gitignore (prettier slaat dat anders over)
const formatted = execFileSync('npx', ['prettier', '--stdin-filepath', committed], { input: readFileSync(out) }).toString();
if (formatted !== readFileSync(committed, 'utf8')) {
  console.error(`API-client wijkt af van openapi.json: draai npm run api:gen en commit ${committed}`);
  process.exit(1);
}
console.log('API-client actueel');
