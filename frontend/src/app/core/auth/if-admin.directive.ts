// *appIfAdmin directive: shows an element (e.g. a New/Edit/Delete button) only to ADMIN users.

import { Directive, TemplateRef, ViewContainerRef, effect, inject } from '@angular/core';
import { AuthService } from './auth.service';

/**
 * Renders its element only for users who may change data (role ADMIN). Read-only users never
 * see write actions; the gateway enforces the same rule (403) for every request anyway.
 *
 *   <button *appIfAdmin mat-flat-button (click)="create()">New</button>
 */
@Directive({ selector: '[appIfAdmin]' })
export class IfAdmin {
  constructor() {
    const template = inject(TemplateRef);
    const container = inject(ViewContainerRef);
    const auth = inject(AuthService);
    let shown = false;
    effect(() => {
      const admin = auth.isAdmin();
      if (admin && !shown) container.createEmbeddedView(template);
      if (!admin && shown) container.clear();
      shown = admin;
    });
  }
}
