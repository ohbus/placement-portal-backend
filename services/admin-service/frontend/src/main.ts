import { bootstrapApplication } from '@angular/platform-browser';
import { Component } from '@angular/core';

@Component({selector: 'app-root', standalone: true, template: '<main><h1>Provider control plane</h1><p>Institution scope is visible on every control.</p></main>'})
class AppComponent {}

bootstrapApplication(AppComponent).catch(() => undefined);
