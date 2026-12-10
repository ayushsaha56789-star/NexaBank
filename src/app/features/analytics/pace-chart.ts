import { ChangeDetectionStrategy, Component, computed, input, signal } from '@angular/core';
import { formatINR } from '../../shared/pipes/inr.pipe';
import { axisINR, hostWidth, monotonePath, niceTicks } from '../../shared/charts/chart-utils';

let uid = 0;

/**
 * Cumulative spending pace: this month (to date) against last month, with the
 * monthly budget as a dashed reference line. One axis, one unit (₹).
 */
@Component({
  selector: 'nx-pace-chart',
  template: `
    <div class="legend">
      <span><i class="sw" style="background: var(--series-2)"></i>This month</span>
      <span><i class="sw" style="background: var(--series-other)"></i>Last month</span>
      @if (budget()) {
        <span><i class="sw dash"></i>Monthly budget</span>
      }
    </div>
    <div class="plot" [style.height.px]="height()">
      <svg [attr.width]="width()" [attr.height]="height()" (pointermove)="onMove($event)" (pointerleave)="hover.set(-1)" role="img" [attr.aria-label]="ariaLabel()">
        <defs>
          <linearGradient [attr.id]="id" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0" stop-color="var(--series-2)" stop-opacity="0.2" />
            <stop offset="1" stop-color="var(--series-2)" stop-opacity="0" />
          </linearGradient>
        </defs>
        @for (t of ticks(); track t) {
          <line class="grid" [attr.x1]="padL" [attr.x2]="width() - padR" [attr.y1]="y(t)" [attr.y2]="y(t)" />
          <text class="axis" [attr.x]="padL - 10" [attr.y]="y(t) + 4" text-anchor="end">{{ fmtAxis(t) }}</text>
        }
        @for (d of xTicks(); track d) {
          <text class="axis" [attr.x]="x(d - 1)" [attr.y]="height() - 6" [attr.text-anchor]="d === days() ? 'end' : d === 1 ? 'start' : 'middle'">{{ d }} {{ monthShort() }}</text>
        }
        @if (budget(); as b) {
          <line class="budget" [attr.x1]="padL" [attr.x2]="width() - padR" [attr.y1]="y(b)" [attr.y2]="y(b)" />
          <text class="budget-label" [attr.x]="width() - padR" [attr.y]="y(b) - 6" text-anchor="end">Budget {{ fmt(b) }}</text>
        }
        <path class="line prev" [attr.d]="prevPath()" pathLength="1" />
        <path class="area" [attr.d]="curArea()" [attr.fill]="'url(#' + id + ')'" />
        <path class="line" [attr.d]="curPath()" stroke="var(--series-2)" pathLength="1" />
        @if (hover() >= 0) {
          <line class="cross" [attr.x1]="x(hover())" [attr.x2]="x(hover())" [attr.y1]="padT" [attr.y2]="height() - padB" />
          @if (previous()[hover()] != null) {
            <circle class="dot" [attr.cx]="x(hover())" [attr.cy]="y(previous()[hover()])" r="5" fill="var(--series-other)" />
          }
          @if (current()[hover()] != null) {
            <circle class="dot" [attr.cx]="x(hover())" [attr.cy]="y(current()[hover()])" r="5" fill="var(--series-2)" />
          }
        } @else if (current().length) {
          <circle class="dot today" [attr.cx]="x(current().length - 1)" [attr.cy]="y(current()[current().length - 1])" r="5" fill="var(--series-2)" />
        }
      </svg>
      @if (hover() >= 0) {
        <div class="tip" [style.left.px]="tipX()" [style.top.px]="padT">
          <div class="tip-title">Day {{ hover() + 1 }}</div>
          <div class="tip-row">
            <i style="background: var(--series-2)"></i><span>This month</span>
            <b class="num">{{ current()[hover()] != null ? fmt(current()[hover()]) : 'Not yet' }}</b>
          </div>
          <div class="tip-row">
            <i style="background: var(--series-other)"></i><span>Last month</span>
            <b class="num">{{ previous()[hover()] != null ? fmt(previous()[hover()]) : '—' }}</b>
          </div>
          @if (current()[hover()] != null && previous()[hover()] != null) {
            <div class="tip-diff" [class.up]="current()[hover()] > previous()[hover()]">
              {{ current()[hover()] > previous()[hover()] ? fmt(current()[hover()] - previous()[hover()]) + ' more' : fmt(previous()[hover()] - current()[hover()]) + ' less' }}
            </div>
          }
        </div>
      }
    </div>
  `,
  styleUrls: ['../../shared/charts/chart.scss', './pace-chart.scss'],
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PaceChart {
  /** Cumulative spend per day, this month (up to today). */
  readonly current = input.required<number[]>();
  /** Cumulative spend per day, last month (whole month). */
  readonly previous = input.required<number[]>();
  readonly days = input.required<number>();
  readonly budget = input<number | null>(null);
  readonly monthShort = input('');
  readonly height = input(250);
  readonly ariaLabel = input('Spending pace chart');

  protected readonly id = 'pace' + ++uid;
  protected readonly width = hostWidth();
  protected readonly hover = signal(-1);
  protected readonly padL = 52;
  protected readonly padR = 14;
  protected readonly padT = 16;
  protected readonly padB = 30;

  protected readonly ticks = computed(() => niceTicks(Math.max(1, ...this.current(), ...this.previous(), this.budget() ?? 0), 4));
  private readonly top = computed(() => this.ticks()[this.ticks().length - 1]);

  x = (i: number) => this.padL + (i / Math.max(1, this.days() - 1)) * (this.width() - this.padL - this.padR);
  y = (v: number) => this.padT + (1 - v / this.top()) * (this.height() - this.padT - this.padB);

  protected readonly xTicks = computed(() => {
    const n = this.days();
    const step = this.width() < 420 ? 10 : 7;
    const out: number[] = [];
    for (let d = 1; d <= n; d += step) out.push(d);
    if (n - out[out.length - 1] >= 4) out.push(n);
    return out;
  });

  private pts = (vals: number[]) => vals.map((v, i) => ({ x: this.x(i), y: this.y(v) }));
  protected readonly prevPath = computed(() => monotonePath(this.pts(this.previous())));
  protected readonly curPath = computed(() => monotonePath(this.pts(this.current())));
  protected readonly curArea = computed(() => {
    const p = this.pts(this.current());
    if (!p.length) return '';
    const base = this.height() - this.padB;
    return `${monotonePath(p)} L${p[p.length - 1].x},${base} L${p[0].x},${base} Z`;
  });

  protected readonly tipX = computed(() => {
    const px = this.x(this.hover());
    return px > this.width() - 200 ? px - 192 : px + 14;
  });

  onMove(e: PointerEvent): void {
    const r = (e.currentTarget as SVGElement).getBoundingClientRect();
    const step = (this.width() - this.padL - this.padR) / Math.max(1, this.days() - 1);
    this.hover.set(Math.max(0, Math.min(this.days() - 1, Math.round((e.clientX - r.left - this.padL) / step))));
  }

  protected fmtAxis = axisINR;
  protected fmt = (v: number) => formatINR(v, { decimals: false });
}
