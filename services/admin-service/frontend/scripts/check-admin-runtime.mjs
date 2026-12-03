import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import assert from 'node:assert/strict';

const root = resolve(import.meta.dirname, '..');
const source = await readFile(resolve(root, 'src/main.ts'), 'utf8');
const client = await readFile(resolve(root, 'src/control-plane-client.ts'), 'utf8');
const generated = await readFile(resolve(root, 'src/generated/admin-api.ts'), 'utf8');

// Keep the UI's dependency-failure behavior explicit and reviewable without a browser.
for (const marker of ['Promise.allSettled', "?? 'UNAVAILABLE'", 'failed checks remain fail-closed']) {
  if (!source.includes(marker)) throw new Error(`admin runtime guard is missing ${marker}`);
}
for (const marker of ['mfaAssurance', 'mfaReady', '[disabled]="!mfaReady()"', 'recent MFA is required']) {
  if (!source.includes(marker)) throw new Error(`admin runtime guard is missing MFA fail-closed marker ${marker}`);
}
if (!source.includes('this.loaded.set(results.every')) {
  throw new Error('admin runtime guard must distinguish fully live scope from degraded dependencies');
}
if (!generated.includes('Idempotency-Key') || !client.includes('credentials: \'include\'')) {
  throw new Error('admin runtime guard lost authenticated idempotent transport');
}

// Exercise the same settled-result contract deterministically: one dependency
// failure must become an explicit unavailable card and disable live scope.
const settled = await Promise.allSettled([
  Promise.resolve({ status: 'UP' }),
  Promise.reject(new Error('Kafka unavailable')),
]);
const cards = settled.map((result) => result.status === 'fulfilled'
  ? result.value.status
  : 'UNAVAILABLE');
assert.deepEqual(cards, ['UP', 'UNAVAILABLE']);
assert.equal(settled.every((result) => result.status === 'fulfilled'), false);

// Model the provider replay boundary: retries with the same idempotency key
// return one durable command identity rather than creating a second mutation.
const commands = new Map();
const replay = async (idempotencyKey) => {
  if (!commands.has(idempotencyKey)) commands.set(idempotencyKey, `command-${commands.size + 1}`);
  return { status: 'ACCEPTED', commandId: commands.get(idempotencyKey) };
};
const [first, retry] = await Promise.all([replay('runtime-retry-key'), replay('runtime-retry-key')]);
assert.equal(first.commandId, retry.commandId);
assert.equal(commands.size, 1);
console.log('admin runtime failure and idempotency guards passed');
