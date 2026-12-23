// Routes of the customers section: /customers (list) and /customers/:id (detail).

import { Routes } from '@angular/router';

export default [
  {
    path: '',
    title: 'Customers',
    loadComponent: () => import('./customer-list-page').then((m) => m.CustomerListPage),
  },
  {
    path: ':id',
    title: 'Customer',
    loadComponent: () => import('./customer-detail-page').then((m) => m.CustomerDetailPage),
  },
] satisfies Routes;
