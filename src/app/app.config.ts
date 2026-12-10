import { provideHttpClient, withFetch, withInterceptors } from '@angular/common/http';
import { ApplicationConfig, inject, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideRouter, withComponentInputBinding, withInMemoryScrolling, withViewTransitions } from '@angular/router';
import { routes } from './app.routes';
import { API_CONFIG } from './core/api/api.config';
import { authInterceptor } from './core/api/auth.interceptor';
import { BankingApi } from './core/api/banking.api';
import { HttpBankingApi } from './core/api/http-banking.api';
import { MockBankingApi } from './core/api/mock-banking.api';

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
    // Mock (LocalStorage) by default; set API_CONFIG.mode to 'http' for the Spring Boot backend.
    MockBankingApi,
    HttpBankingApi,
    {
      provide: BankingApi,
      useFactory: () => (inject(API_CONFIG).mode === 'http' ? inject(HttpBankingApi) : inject(MockBankingApi)),
    },
  ],
};
