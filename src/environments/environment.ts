import type { ApiConfig } from '../app/core/api/api.config';

/**
 * Default build (also what Render deploys): the in-browser demo backend, no server needed.
 * `ng serve --configuration backend` / `npm run start:backend` swaps in environment.backend.ts.
 */
export const environment: { api: ApiConfig } = {
  api: { mode: 'mock', baseUrl: '/api/v1' },
};
