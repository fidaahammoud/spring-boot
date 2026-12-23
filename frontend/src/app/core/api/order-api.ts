// HTTP client for order-service: list, get, create (customer + product ids), accept (pay).
// Calls /api/order/... (Nginx -> gateway -> order-service).

import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from '../config/api-config';
import { Order, OrderRequest } from '../models/order';

/**
 * order-service through the gateway (`/order/**`). The backend prices the order, applies the
 * discounts, chooses the paying account and decides ACCEPTED or REJECTED: the client only sends
 * the customer and the product ids.
 */
@Injectable({ providedIn: 'root' })
export class OrderApi {
  private readonly http = inject(HttpClient);
  private readonly url = `${inject(API_BASE_URL)}/order`;

  /** Newest first. */
  list(): Observable<Order[]> {
    return this.http.get<Order[]>(`${this.url}/`);
  }

  get(id: number): Observable<Order> {
    return this.http.get<Order>(`${this.url}/${id}`);
  }

  /** 200 with status ACCEPTED or REJECTED; 422 for an unknown customer/product; 503 if a dependency is down. */
  create(request: OrderRequest): Observable<Order> {
    return this.http.post<Order>(`${this.url}/`, request);
  }

  /** Pays an ACCEPTED order (-> DONE). 409 for any other status or when the account cannot pay. */
  accept(id: number): Observable<Order> {
    return this.http.put<Order>(`${this.url}/${id}`, null);
  }
}
