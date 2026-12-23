// Root component (<app-root>): only a <router-outlet>; the router picks the page to show.

import { ChangeDetectionStrategy, Component } from '@angular/core';
import { RouterOutlet } from '@angular/router';

@Component({
  selector: 'app-root',
  imports: [RouterOutlet],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: '<router-outlet />',
  host: { class: 'block h-full' },
})
export class App {}
