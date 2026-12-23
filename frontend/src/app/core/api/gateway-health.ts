// Checks whether the API gateway is up (GET /api/actuator/health). Used by the top-bar
// status dot and the dashboard.

import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, map, of } from 'rxjs';
import { API_BASE_URL } from '../config/api-config';

export type GatewayStatus = 'up' | 'down';

/** The gateway's own Actuator health endpoint (not routed to a service). */
@Injectable({ providedIn: 'root' })
export class GatewayHealth {
  private readonly http = inject(HttpClient);
  private readonly url = `${inject(API_BASE_URL)}/actuator/health`;

  check(): Observable<GatewayStatus> {
    return this.http.get<{ status: string }>(this.url).pipe(
      map((health) => (health.status === 'UP' ? 'up' : 'down') as GatewayStatus),
      catchError(() => of<GatewayStatus>('down')),
    );
  }
}
