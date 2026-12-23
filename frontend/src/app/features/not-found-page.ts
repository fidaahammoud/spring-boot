// 404 page, shown for any unknown URL.

import { ChangeDetectionStrategy, Component } from '@angular/core';
import { MatButton } from '@angular/material/button';
import { RouterLink } from '@angular/router';
import { EmptyState } from '../shared/components/empty-state';

@Component({
  selector: 'app-not-found-page',
  imports: [EmptyState, MatButton, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="card mt-8">
      <app-empty-state
        icon="travel_explore"
        title="Page not found"
        message="This address does not match any page."
      >
        <a mat-flat-button routerLink="/dashboard">Back to the dashboard</a>
      </app-empty-state>
    </div>
  `,
})
export class NotFoundPage {}
