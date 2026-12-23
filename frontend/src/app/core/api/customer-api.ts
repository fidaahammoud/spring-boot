// HTTP client for customer-service: list, get, get with accounts, create, update, delete.
// Calls /api/customer/... (Nginx -> gateway -> customer-service).

import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from '../config/api-config';
import { Customer, CustomerPayload } from '../models/customer';

/** customer-service through the gateway (`/customer/**`). */
@Injectable({ providedIn: 'root' })
export class CustomerApi {
  private readonly http = inject(HttpClient);
  private readonly url = `${inject(API_BASE_URL)}/customer`;

  list(): Observable<Customer[]> {
    return this.http.get<Customer[]>(`${this.url}/`);
  }

  get(id: number): Observable<Customer> {
    return this.http.get<Customer>(`${this.url}/${id}`);
  }

  /** The customer and its accounts (customer-service calls account-service: 503 if it is down). */
  getWithAccounts(id: number): Observable<Customer> {
    return this.http.get<Customer>(`${this.url}/withAccounts/${id}`);
  }

  create(customer: CustomerPayload): Observable<Customer> {
    return this.http.post<Customer>(`${this.url}/`, { ...customer, id: undefined });
  }

  update(customer: CustomerPayload & { id: number }): Observable<Customer> {
    return this.http.put<Customer>(`${this.url}/`, customer);
  }

  /** 409 while the customer still owns accounts. */
  delete(id: number): Observable<void> {
    return this.http.delete<void>(`${this.url}/${id}`);
  }
}
