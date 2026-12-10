import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, throwError } from 'rxjs';
import { StorageService } from '../services/storage.service';
import { API_CONFIG, TOKEN_KEY } from './api.config';

/**
 * Adds `Authorization: Bearer <jwt>` to calls to our own API, and sends the user back to
 * /login when the backend answers 401 (expired or revoked token).
 * Only active in `http` mode; the mock backend makes no HTTP calls.
 */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const { baseUrl } = inject(API_CONFIG);
  const storage = inject(StorageService);
  const router = inject(Router);

  if (!req.url.startsWith(baseUrl)) return next(req);

  const token = storage.get<string | null>(TOKEN_KEY, null);
  const authed = token ? req.clone({ setHeaders: { Authorization: `Bearer ${token}` } }) : req;

  return next(authed).pipe(
    catchError((err: unknown) => {
      if (err instanceof HttpErrorResponse && err.status === 401 && !req.url.includes('/auth/')) {
        storage.remove(TOKEN_KEY);
        storage.remove('session');
        void router.navigate(['/login'], { queryParams: { expired: 1 } });
      }
      return throwError(() => err);
    }),
  );
};
