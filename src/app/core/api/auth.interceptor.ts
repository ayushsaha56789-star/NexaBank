import { HttpErrorResponse, HttpInterceptorFn, HttpRequest } from '@angular/common/http';
import { inject } from '@angular/core';
import { catchError, from, switchMap, throwError } from 'rxjs';
import { AuthService } from '../services/auth.service';
import { API_CONFIG } from './api.config';
import { AuthTokens } from './auth-tokens';

/**
 * For calls to our own API (http mode only; the mock backend makes no HTTP calls):
 *
 * - adds `Authorization: Bearer <access token>` from memory ({@link AuthTokens});
 * - sends cookies with /auth/ calls, where the HttpOnly refresh cookie lives;
 * - on a 401 from any other call, refreshes once (shared with any other call that failed at the
 *   same moment), retries the request with the new token, and signs out if the refresh fails.
 */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const { baseUrl } = inject(API_CONFIG);
  if (!req.url.startsWith(baseUrl)) return next(req);

  const tokens = inject(AuthTokens);
  const auth = inject(AuthService);
  const authCall = req.url.startsWith(baseUrl + '/auth/');
  const base = authCall ? req.clone({ withCredentials: true }) : req;

  return next(withToken(base, tokens.access())).pipe(
    catchError((err: unknown) => {
      if (!(err instanceof HttpErrorResponse) || err.status !== 401 || authCall) return throwError(() => err);
      return from(auth.refresh()).pipe(
        switchMap((ok) => {
          if (!ok) {
            auth.expire();
            return throwError(() => err);
          }
          return next(withToken(base, tokens.access()));
        }),
      );
    }),
  );
};

function withToken<T>(req: HttpRequest<T>, token: string | null): HttpRequest<T> {
  return token ? req.clone({ setHeaders: { Authorization: `Bearer ${token}` } }) : req;
}
