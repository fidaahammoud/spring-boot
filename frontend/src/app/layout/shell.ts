// Shell: the frame around every logged-in page (side menu, top bar with user, logout and
// gateway status, page content). Template: shell.html, styles: shell.scss.

import { BreakpointObserver } from '@angular/cdk/layout';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { MatButton, MatIconButton } from '@angular/material/button';
import { MatIcon } from '@angular/material/icon';
import { MatDivider } from '@angular/material/divider';
import { MatMenuModule } from '@angular/material/menu';
import { MatSidenav, MatSidenavModule } from '@angular/material/sidenav';
import { MatToolbar } from '@angular/material/toolbar';
import { MatTooltip } from '@angular/material/tooltip';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { Observable, filter, map, switchMap, timer } from 'rxjs';
import { GatewayHealth, GatewayStatus } from '../core/api/gateway-health';
import { AuthService } from '../core/auth/auth.service';
import { IfAdmin } from '../core/auth/if-admin.directive';
import { initials } from '../shared/utils/text';
import { NAV_ITEMS } from './navigation';

/** Application frame: sidebar (side on desktop, drawer on small screens), top bar, content. */
@Component({
  selector: 'app-shell',
  imports: [
    RouterOutlet,
    RouterLink,
    RouterLinkActive,
    MatSidenavModule,
    MatToolbar,
    MatIcon,
    MatIconButton,
    MatButton,
    MatTooltip,
    MatMenuModule,
    MatDivider,
    IfAdmin,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './shell.html',
  styleUrl: './shell.scss',
})
export class Shell {
  private readonly router = inject(Router);
  private readonly health = inject(GatewayHealth);
  private readonly sidenav = viewChild.required(MatSidenav);

  private readonly auth = inject(AuthService);

  protected readonly navItems = NAV_ITEMS;
  protected readonly user = this.auth.user;
  protected readonly isAdmin = this.auth.isAdmin;
  protected readonly userInitials = computed(() => initials(this.user()?.username ?? ''));
  protected readonly signingOut = signal(false);

  protected readonly isCompact = toSignal(
    inject(BreakpointObserver)
      .observe('(max-width: 1023.98px)')
      .pipe(map((state) => state.matches)),
    { initialValue: false },
  );

  /** Gateway reachability, checked on start and every 60 s. */
  protected readonly gatewayStatus = toSignal(
    timer(0, 60_000).pipe(
      switchMap((): Observable<GatewayStatus | 'checking'> => this.health.check()),
    ),
    { initialValue: 'checking' as const },
  );

  protected readonly gatewayLabel = computed(() => {
    switch (this.gatewayStatus()) {
      case 'up':
        return 'API online';
      case 'down':
        return 'API unreachable';
      default:
        return 'Checking API…';
    }
  });

  constructor() {
    // Close the drawer after navigating on small screens (it starts closed there).
    this.router.events
      .pipe(
        filter((event) => event instanceof NavigationEnd),
        takeUntilDestroyed(),
      )
      .subscribe(() => {
        if (this.isCompact()) this.sidenav().close();
      });
  }

  protected signOut(): void {
    this.signingOut.set(true);
    this.auth.logout().subscribe({ complete: () => this.signingOut.set(false) });
  }
}
