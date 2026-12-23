// Provides API_BASE_URL ('/api'), the prefix every API client puts in front of its URLs.

import { InjectionToken } from '@angular/core';
import { environment } from '../../../environments/environment';

/** Base URL of the API Gateway as seen from the browser (same origin, see environment.ts). */
export const API_BASE_URL = new InjectionToken<string>('API_BASE_URL', {
  providedIn: 'root',
  factory: () => environment.apiBaseUrl,
});
