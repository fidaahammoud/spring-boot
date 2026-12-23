// Routes of the accounts section: /accounts (list) and /accounts/:id (detail).

import { Routes } from '@angular/router';

export default [
  {
    path: '',
    title: 'Accounts',
    loadComponent: () => import('./account-list-page').then((m) => m.AccountListPage),
  },
  {
    path: ':id',
    title: 'Account',
    loadComponent: () => import('./account-detail-page').then((m) => m.AccountDetailPage),
  },
] satisfies Routes;
