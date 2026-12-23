// HTTP client for product-service: list, get, create, update, delete.
// Calls /api/product/... (Nginx -> gateway -> product-service).

import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from '../config/api-config';
import { Product, ProductPayload } from '../models/product';

/** product-service through the gateway (`/product/**`). */
@Injectable({ providedIn: 'root' })
export class ProductApi {
  private readonly http = inject(HttpClient);
  private readonly url = `${inject(API_BASE_URL)}/product`;

  list(): Observable<Product[]> {
    return this.http.get<Product[]>(`${this.url}/`);
  }

  get(id: number): Observable<Product> {
    return this.http.get<Product>(`${this.url}/${id}`);
  }

  create(product: ProductPayload): Observable<Product> {
    return this.http.post<Product>(`${this.url}/`, { ...product, id: undefined });
  }

  update(product: ProductPayload & { id: number }): Observable<Product> {
    return this.http.put<Product>(`${this.url}/`, product);
  }

  delete(id: number): Observable<void> {
    return this.http.delete<void>(`${this.url}/${id}`);
  }
}
