// Reusable component <app-page-header>: page title, subtitle, breadcrumbs and action buttons.

import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { MatIcon } from '@angular/material/icon';

export interface Breadcrumb {
  label: string;
  link?: string;
}

/** Page title, optional breadcrumbs and an actions slot (`<ng-content select="[actions]">`). */
@Component({
  selector: 'app-page-header',
  imports: [RouterLink, MatIcon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (breadcrumbs().length) {
      <nav aria-label="Breadcrumb" class="mb-2">
        <ol class="flex flex-wrap items-center gap-1 text-sm text-slate-500">
          @for (crumb of breadcrumbs(); track crumb.label; let last = $last) {
            <li class="flex items-center gap-1">
              @if (crumb.link && !last) {
                <a [routerLink]="crumb.link" class="hover:text-indigo-600 hover:underline">{{
                  crumb.label
                }}</a>
              } @else {
                <span [attr.aria-current]="last ? 'page' : null" class="text-slate-700">{{
                  crumb.label
                }}</span>
              }
              @if (!last) {
                <mat-icon class="!h-4 !w-4 !text-base leading-4 text-slate-400" aria-hidden="true"
                  >chevron_right</mat-icon
                >
              }
            </li>
          }
        </ol>
      </nav>
    }
    <div class="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between">
      <div class="min-w-0">
        <h1 class="truncate text-2xl font-semibold tracking-tight text-slate-900">{{ title() }}</h1>
        @if (subtitle()) {
          <p class="mt-1 text-sm text-slate-500">{{ subtitle() }}</p>
        }
      </div>
      <div class="flex flex-wrap items-center gap-2">
        <ng-content select="[actions]" />
      </div>
    </div>
  `,
  host: { class: 'block mb-6' },
})
export class PageHeader {
  readonly title = input.required<string>();
  readonly subtitle = input<string>();
  readonly breadcrumbs = input<Breadcrumb[]>([]);
}
