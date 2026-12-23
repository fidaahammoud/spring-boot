// Reusable component <app-skeleton>: grey placeholder rows while data is loading.

import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

/** Placeholder rows while a table or panel loads. */
@Component({
  selector: 'app-skeleton',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="space-y-3 p-5" aria-busy="true" aria-live="polite">
      <span class="sr-only">Loading…</span>
      @for (row of rowsArray(); track row) {
        <div class="flex items-center gap-4">
          <div class="skeleton h-4 w-1/6"></div>
          <div class="skeleton h-4 flex-1"></div>
          <div class="skeleton h-4 w-1/5"></div>
        </div>
      }
    </div>
  `,
})
export class Skeleton {
  readonly rows = input(5);
  protected readonly rowsArray = computed(() => Array.from({ length: this.rows() }, (_, i) => i));
}
