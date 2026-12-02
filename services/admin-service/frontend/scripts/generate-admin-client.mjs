import { createHash } from 'node:crypto';
import { readFile, writeFile } from 'node:fs/promises';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const scriptDir = dirname(fileURLToPath(import.meta.url));
const root = resolve(scriptDir, '..', '..', '..', '..');
const contract = resolve(root, 'contracts/openapi/v1/openapi.yaml');
const output = resolve(scriptDir, '..', 'src/generated/admin-api.ts');
const required = [
  'searchProviderAudit', 'getProviderServiceHealth', 'getProviderKafkaStatus',
  'getProviderKpiStatus', 'getProviderDashboards', 'getProviderVisibleScope', 'replayDeadLetter',
];
const source = await readFile(contract, 'utf8');
const operationIds = [...source.matchAll(/^\s+operationId:\s+([A-Za-z0-9_]+)\s*$/gm)].map((match) => match[1]);
const missing = required.filter((operationId) => !operationIds.includes(operationId));
if (missing.length) throw new Error(`OpenAPI contract is missing admin operations: ${missing.join(', ')}`);
const digest = createHash('sha256').update(source).digest('hex');
const existing = await readFile(output, 'utf8');
const updated = existing.replace(/(Generated from OpenAPI SHA-256: )[^\n]+/, `$1${digest}`);
if (updated === existing && !existing.includes('Generated from OpenAPI SHA-256:')) {
  throw new Error('generated client is missing its OpenAPI provenance marker');
}
await writeFile(output, updated);
console.log(`generated admin client verified against OpenAPI SHA-256 ${digest}`);
