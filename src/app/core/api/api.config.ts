import { InjectionToken } from '@angular/core';
import { environment } from '../../../environments/environment';

/**
 * Where the app gets its banking data.
 *
 * - `mock`: the LocalStorage demo backend ({@link MockBankingApi}). Default; needs no server.
 * - `http`: the Spring Boot REST API ({@link HttpBankingApi}) at `baseUrl`.
 *
 * The value comes from src/environments: `mock` by default, `http` in the `backend` configuration
 * (`npm run start:backend`), where proxy.conf.json forwards /api to Spring Boot on its dev port 8081,
 * so the browser never needs CORS.
 */
export interface ApiConfig {
  mode: 'mock' | 'http';
  /** Base URL of the REST API, without a trailing slash, e.g. `/api/v1` or `https://api.example.com/api/v1`. */
  baseUrl: string;
}

export const DEFAULT_API_CONFIG: ApiConfig = environment.api;

export const API_CONFIG = new InjectionToken<ApiConfig>('API_CONFIG', {
  providedIn: 'root',
  factory: () => DEFAULT_API_CONFIG,
});
