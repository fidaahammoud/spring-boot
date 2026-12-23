// URL -> page map. /login is public; every other page is inside the Shell (menu + top bar)
// and needs a session (authGuard). Feature pages are lazy-loaded.

import { Routes } from '@angular/router';
import { authGuard, guestGuard } from './core/auth/auth.guards';
import { Shell } from './layout/shell';

/** Every feature is lazy-loaded; `title` feeds the browser tab (see app.config). */
export const routes: Routes = [
  {
    path: 'login',
    title: 'Sign in',
    canActivate: [guestGuard],
    loadComponent: () => import('./features/auth/login-page').then((m) => m.LoginPage),
  },
  {
    path: '',
    component: Shell,
    canActivate: [authGuard],
    canActivateChild: [authGuard],
    children: [
      { path: '', pathMatch: 'full', redirectTo: 'dashboard' },
      {
        path: 'dashboard',
        title: 'Dashboard',
        loadComponent: () =>
          import('./features/dashboard/dashboard-page').then((m) => m.DashboardPage),
      },
      { path: 'customers', loadChildren: () => import('./features/customers/customer.routes') },
      { path: 'accounts', loadChildren: () => import('./features/accounts/account.routes') },
      { path: 'products', loadChildren: () => import('./features/products/product.routes') },
      { path: 'orders', loadChildren: () => import('./features/orders/order.routes') },
      {
        path: '**',
        title: 'Page not found',
        loadComponent: () => import('./features/not-found-page').then((m) => m.NotFoundPage),
      },
    ],
  },
];
