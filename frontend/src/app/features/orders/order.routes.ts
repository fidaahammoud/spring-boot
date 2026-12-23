// Routes of the orders section: /orders (list), /orders/new (create, ADMIN only),
// /orders/:id (detail).

import { Routes } from '@angular/router';
import { adminGuard } from '../../core/auth/auth.guards';

export default [
  {
    path: '',
    title: 'Orders',
    loadComponent: () => import('./order-list-page').then((m) => m.OrderListPage),
  },
  {
    path: 'new',
    title: 'New order',
    canActivate: [adminGuard],
    loadComponent: () => import('./order-create-page').then((m) => m.OrderCreatePage),
  },
  {
    path: ':id',
    title: 'Order',
    loadComponent: () => import('./order-detail-page').then((m) => m.OrderDetailPage),
  },
] satisfies Routes;
