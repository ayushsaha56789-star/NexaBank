import type { ApiConfig } from '../app/core/api/api.config';

/**
 * Talks to the Spring Boot API. In `ng serve --configuration backend`, proxy.conf.json forwards
 * /api to http://localhost:8081 (the backend dev profile's port). For a hosted API, set baseUrl to its full URL, e.g.
 * https://nexabank-api.onrender.com/api/v1 (the API must then allow this site's origin in CORS).
 */
export const environment: { api: ApiConfig } = {
  api: { mode: 'http', baseUrl: '/api/v1' },
};
