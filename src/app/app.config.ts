import { provideHttpClient, withFetch, withInterceptors } from '@angular/common/http';
import { ApplicationConfig, inject, provideAppInitializer, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideRouter, withComponentInputBinding, withInMemoryScrolling, withViewTransitions } from '@angular/router';
import { routes } from './app.routes';
import { API_CONFIG } from './core/api/api.config';
import { authInterceptor } from './core/api/auth.interceptor';
import { BankingApi } from './core/api/banking.api';
import { HttpBankingApi } from './core/api/http-banking.api';
import { MockBankingApi } from './core/api/mock-banking.api';
import { AuthService } from './core/services/auth.service';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideRouter(
      routes,
      withViewTransitions({ skipInitialTransition: true }),
      withComponentInputBinding(),
      withInMemoryScrolling({ scrollPositionRestoration: 'top', anchorScrolling: 'enabled' }),
    ),
    provideHttpClient(withFetch(), withInterceptors([authInterceptor])),
    // Http mode: bring back the session from the refresh cookie before the router's guards run.
    provideAppInitializer(() => inject(AuthService).restore()),
    // Mock (LocalStorage) by default; the `backend` build configuration switches to the Spring Boot API.
    MockBankingApi,
    HttpBankingApi,
    {
      provide: BankingApi,
      useFactory: () => (inject(API_CONFIG).mode === 'http' ? inject(HttpBankingApi) : inject(MockBankingApi)),
    },
  ],
};
