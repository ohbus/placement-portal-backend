import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';

const root = resolve(import.meta.dirname, '..');
const source = await readFile(resolve(root, 'src/main.ts'), 'utf8');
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
console.log('admin Material component constraints passed');
