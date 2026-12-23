// Reusable component <app-stat-card>: a number tile (label, value, hint) used on the dashboard.

import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { MatIcon } from '@angular/material/icon';
import { Tone } from '../utils/order-status';

/** KPI tile: label, value and an optional hint line. Shows a skeleton while `loading`. */
@Component({
  selector: 'app-stat-card',
  imports: [MatIcon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="card flex h-full items-start gap-4 p-5">
      <div class="icon-chip" [class]="'icon-chip-' + tone()" aria-hidden="true">
        <mat-icon>{{ icon() }}</mat-icon>
      </div>
      <div class="min-w-0 flex-1">
        <p class="text-sm font-medium text-slate-500">{{ label() }}</p>
        @if (loading()) {
          <div class="skeleton mt-2 h-7 w-24"></div>
          <div class="skeleton mt-2 h-3 w-32"></div>
        } @else {
          <p class="mt-1 truncate text-2xl font-semibold tabular-nums text-slate-900">
            {{ value() }}
          </p>
          @if (hint()) {
            <p class="mt-1 truncate text-xs text-slate-500">{{ hint() }}</p>
          }
        }
      </div>
    </div>
  `,
})
export class StatCard {
  readonly label = input.required<string>();
  readonly value = input<string | number | null>(null);
  readonly hint = input<string>();
  readonly icon = input('insights');
  readonly tone = input<Tone>('accent');
  readonly loading = input(false);
}
