import { InjectionToken } from '@angular/core';

/**
 * Where the app gets its banking data.
 *
 * - `mock`: the LocalStorage demo backend ({@link MockBankingApi}). Default; needs no server.
 * - `http`: the Spring Boot REST API ({@link HttpBankingApi}) at `baseUrl`.
 *
 * To switch, change `mode` in {@link DEFAULT_API_CONFIG} (or provide `API_CONFIG` in app.config.ts).
 * In development, point `baseUrl` at `/api/v1` and add an Angular dev-server proxy to the
 * Spring Boot port, so the browser never needs CORS.
 */
export interface ApiConfig {
  mode: 'mock' | 'http';
  /** Base URL of the REST API, without a trailing slash, e.g. `/api/v1` or `https://api.example.com/api/v1`. */
  baseUrl: string;
}

export const DEFAULT_API_CONFIG: ApiConfig = {
  mode: 'mock',
  baseUrl: '/api/v1',
};

export const API_CONFIG = new InjectionToken<ApiConfig>('API_CONFIG', {
  providedIn: 'root',
  factory: () => DEFAULT_API_CONFIG,
});

/** LocalStorage key (via StorageService) holding the JWT issued by the backend. */
export const TOKEN_KEY = 'token';
