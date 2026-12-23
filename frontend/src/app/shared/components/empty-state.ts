// Reusable component <app-empty-state>: shown when a list is empty.

import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { MatIcon } from '@angular/material/icon';

/** Shown when a list has nothing to display; an action can be projected. */
@Component({
  selector: 'app-empty-state',
  imports: [MatIcon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col items-center justify-center px-6 py-12 text-center" role="status">
      <div
        class="mb-4 flex h-12 w-12 items-center justify-center rounded-full bg-slate-100 text-slate-500"
      >
        <mat-icon aria-hidden="true">{{ icon() }}</mat-icon>
      </div>
      <h2 class="text-base font-semibold text-slate-900">{{ title() }}</h2>
      @if (message()) {
        <p class="mt-1 max-w-sm text-sm text-slate-500">{{ message() }}</p>
      }
      <div class="mt-4"><ng-content /></div>
    </div>
  `,
})
export class EmptyState {
  readonly title = input.required<string>();
  readonly message = input<string>();
  readonly icon = input('inbox');
}
