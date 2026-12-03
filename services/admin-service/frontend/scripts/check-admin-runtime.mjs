import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';

const root = resolve(import.meta.dirname, '..');
const source = await readFile(resolve(root, 'src/main.ts'), 'utf8');
const client = await readFile(resolve(root, 'src/control-plane-client.ts'), 'utf8');
const generated = await readFile(resolve(root, 'src/generated/admin-api.ts'), 'utf8');

// Keep the UI's dependency-failure behavior explicit and reviewable without a browser.
for (const marker of ['Promise.allSettled', "?? 'UNAVAILABLE'", 'failed checks remain fail-closed']) {
  if (!source.includes(marker)) throw new Error(`admin runtime guard is missing ${marker}`);
}
if (!source.includes('this.loaded.set(results.every')) {
  throw new Error('admin runtime guard must distinguish fully live scope from degraded dependencies');
}
if (!generated.includes('Idempotency-Key') || !client.includes('credentials: \'include\'')) {
  throw new Error('admin runtime guard lost authenticated idempotent transport');
}
console.log('admin runtime failure and idempotency guards passed');
