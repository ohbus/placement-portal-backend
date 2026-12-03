import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';

const root = resolve(import.meta.dirname, '..');
const source = await readFile(resolve(root, 'src/main.ts'), 'utf8');
const client = await readFile(resolve(root, 'src/control-plane-client.ts'), 'utf8');
const generated = await readFile(resolve(root, 'src/generated/admin-api.ts'), 'utf8');
const contract = await readFile(resolve(root, '..', '..', '..', 'contracts/openapi/v1/openapi.yaml'), 'utf8');
const expectedDigest = createHash('sha256').update(contract).digest('hex');
const digest = generated.match(/Generated from OpenAPI SHA-256: ([a-f0-9]{64})/)?.[1];
if (digest !== expectedDigest) throw new Error('generated admin client is stale; run npm run generate:client');
const packageJson = JSON.parse(await readFile(resolve(root, 'package.json'), 'utf8'));
const required = ['MatButtonModule', 'MatCardModule', 'MatFormFieldModule', 'MatInputModule', 'MatToolbarModule'];
for (const name of required) {
  if (!source.includes(`import { ${name} }`) || !source.includes(name)) {
    throw new Error(`admin UI must use Angular Material component ${name}`);
  }
}
if (!packageJson.dependencies?.['@angular/material']) throw new Error('admin UI must declare @angular/material');
for (const selector of ['mat-toolbar', 'mat-form-field', 'mat-card', 'mat-flat-button']) {
  if (!source.includes(selector)) throw new Error(`admin UI is missing Material selector ${selector}`);
}
for (const marker of ['aria-labelledby', 'role="status"', 'role="alert"', 'type="button"']) {
  if (!source.includes(marker)) throw new Error(`admin UI is missing accessibility marker ${marker}`);
}
for (const marker of ['MFA required', '[disabled]="!mfaReady()"']) {
  if (!source.includes(marker)) throw new Error(`admin UI is missing MFA-sensitive control marker ${marker}`);
}
if (/(\/students|\/applications|\/faculty|\/academic)/.test(source + client + generated)) {
  throw new Error('admin UI contains a business mutation route');
}
for (const marker of ["credentials: 'include'", 'X-Access-Reason', 'Idempotency-Key']) {
  if (!(client + generated).includes(marker)) throw new Error(`admin client is missing ${marker}`);
}
for (const marker of ['AuditQuery', 'Object.entries(query)', 'nextCursor']) {
  if (!(client + generated).includes(marker)) throw new Error(`admin client is missing bounded audit filtering: ${marker}`);
}
console.log('admin Material component constraints passed');
