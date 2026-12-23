// HTTP client for account-service: list, get, by customer, create, update, withdraw, delete.
// Calls /api/account/... (Nginx -> gateway -> account-service).

import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from '../config/api-config';
import { Account, AccountPayload } from '../models/account';

/** account-service through the gateway (`/account/**`). */
@Injectable({ providedIn: 'root' })
export class AccountApi {
  private readonly http = inject(HttpClient);
  private readonly url = `${inject(API_BASE_URL)}/account`;

  list(): Observable<Account[]> {
    return this.http.get<Account[]>(`${this.url}/`);
  }

  get(id: number): Observable<Account> {
    return this.http.get<Account>(`${this.url}/${id}`);
  }

  listByCustomer(customerId: number): Observable<Account[]> {
    return this.http.get<Account[]>(`${this.url}/customer/${customerId}`);
  }

  create(account: AccountPayload): Observable<Account> {
    return this.http.post<Account>(`${this.url}/`, { ...account, id: undefined });
  }

  update(account: AccountPayload & { id: number }): Observable<Account> {
    return this.http.put<Account>(`${this.url}/`, account);
  }

  /** Amount must be a positive integer (400 otherwise); 409 when the balance is too low. */
  withdraw(id: number, amount: number): Observable<Account> {
    return this.http.put<Account>(`${this.url}/withdraw/${id}/${amount}`, null);
  }

  delete(id: number): Observable<void> {
    return this.http.delete<void>(`${this.url}/${id}`);
  }
}
