import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { ThemeService } from './core/services/theme.service';
import { I18nService } from './core/services/i18n.service';
import { MpinSetupOutlet } from './shared/ui/mpin-setup-outlet';
import { StepUpOutlet } from './shared/ui/step-up-outlet';
import { ToastOutlet } from './shared/ui/toast-outlet';

@Component({
  selector: 'nx-root',
  imports: [RouterOutlet, ToastOutlet, StepUpOutlet, MpinSetupOutlet],
  template: `<router-outlet /><nx-toast-outlet /><nx-step-up-outlet /><nx-mpin-setup-outlet />`,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class App {
  // Instantiated eagerly so theme + language are applied on every route.
  protected readonly theme = inject(ThemeService);
  protected readonly i18n = inject(I18nService);
}
