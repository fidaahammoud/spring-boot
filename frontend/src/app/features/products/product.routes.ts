// Routes of the products section: /products (list) and /products/:id (detail).

import { Routes } from '@angular/router';

export default [
  {
    path: '',
    title: 'Products',
    loadComponent: () => import('./product-list-page').then((m) => m.ProductListPage),
  },
  {
    path: ':id',
    title: 'Product',
    loadComponent: () => import('./product-detail-page').then((m) => m.ProductDetailPage),
  },
] satisfies Routes;
