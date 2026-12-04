// implements: [S6, A15, A16, ux.a11y, ux.error_ux, AC119, AC120, T35] — meldingen: bevestigen en snoozen
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { errorMessage } from '../api/http-errors';
import { AlertItem, SNOOZE_DAYS, alertActions, alertDetail, alertRank, alertStatusInfo, alertTitle, localIsoToday, snoozeDate } from './alert-model';

type Filter = 'actief' | 'opgelost';
const msg = (e: unknown) => (e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');

@Component({
  selector: 'app-alerts',
  imports: [RouterLink],
  template: `
    <main class="alerts">
      <h1>Meldingen</h1>
      <div class="filters" role="group" aria-label="Toon">
        <button type="button" [attr.aria-pressed]="filter() === 'actief'" (click)="filter.set('actief')">Actief</button>
        <button type="button" [attr.aria-pressed]="filter() === 'opgelost'" (click)="filter.set('opgelost')">Opgelost</button>
      </div>
      @if (error()) { <p role="alert" class="error">{{ error() }}</p> }
      @if (loadError()) {
        <div class="error-box">
          <p role="alert" class="error">{{ loadError() }}</p>
          <button type="button" (click)="load()">Opnieuw proberen</button>
        </div>
      } @else if (loaded()) {
        @if (shown().length === 0) {
          <p class="empty">{{ filter() === 'actief' ? 'Geen openstaande meldingen' : 'Geen opgeloste meldingen' }}</p>
        } @else {
          <ul class="alert-list">
            @for (a of shown(); track a.id) {
              <li class="alert" [attr.data-status]="a.status">
                <div class="alert-main">
                  <h2>
                    @if (a.productId) { <a [routerLink]="['/producten', a.productId]">{{ title(a) }}</a> }
                    @else if (a.invoiceId) { <a [routerLink]="['/facturen', a.invoiceId]">{{ title(a) }}</a> }
                    @else { {{ title(a) }} }
                  </h2>
                  <p class="detail">{{ detail(a) }}</p>
                  <span class="chip" [attr.data-tone]="info(a).tone">{{ info(a).icon }} {{ info(a).text }}</span>
                </div>
                @if (actions(a.status); as act) {
                  @if (act.ack || act.snooze) {
                    <div class="alert-actions">
                      @if (act.ack) { <button type="button" (click)="ack(a)">Bevestigen</button> }
                      @if (act.snooze) {
                        <label class="visually-hidden" [for]="'snooze-' + a.id">Snooze voor</label>
                        <select [id]="'snooze-' + a.id" [value]="days()[a.id] ?? 7" (change)="setDays(a.id, $any($event.target).value)">
                          @for (d of snoozeDays; track d) { <option [value]="d" [selected]="d === (days()[a.id] ?? 7)">{{ d }} {{ d === 1 ? 'dag' : 'dagen' }}</option> }
                        </select>
                        <button type="button" (click)="snooze(a)">Snooze</button>
                      }
                    </div>
                  }
                }
              </li>
            }
          </ul>
        }
      } @else {
        <p>Laden…</p>
      }
    </main>
  `,
})
export class AlertsPage implements OnInit {
  private readonly http = inject(HttpClient);
  readonly snoozeDays = SNOOZE_DAYS;
  readonly items = signal<AlertItem[]>([]);
  readonly loaded = signal(false);
  readonly loadError = signal('');
  readonly error = signal('');
  readonly filter = signal<Filter>('actief');
  readonly days = signal<Record<string, number>>({});
  readonly shown = computed(() => {
    const active = this.filter() === 'actief';
    return this.items().filter((a) => (a.status !== 'resolved') === active).map((a, i) => ({ a, i })).sort((x, y) => alertRank(x.a.status) - alertRank(y.a.status) || x.i - y.i).map((x) => x.a);
  });

  title = alertTitle;
  detail = alertDetail;
  info = alertStatusInfo;
  actions = alertActions;

  ngOnInit(): void { void this.load(); }

  async load(): Promise<void> {
    this.loadError.set('');
    try {
      this.items.set(await firstValueFrom(this.http.get<AlertItem[]>('/api/alerts?status=all')));
      this.loaded.set(true);
    } catch (e) { this.loadError.set(msg(e)); }
  }

  setDays(id: string, value: string): void { this.days.update((d) => ({ ...d, [id]: Number(value) })); }

  private replace(updated: AlertItem): void { this.items.update((l) => l.map((x) => (x.id === updated.id ? updated : x))); }

  async ack(a: AlertItem): Promise<void> {
    this.error.set('');
    try { this.replace(await firstValueFrom(this.http.post<AlertItem>(`/api/alerts/${a.id}/ack`, null))); }
    catch (e) { this.error.set(msg(e)); }
  }

  async snooze(a: AlertItem): Promise<void> {
    this.error.set('');
    const until = snoozeDate(localIsoToday(new Date()), this.days()[a.id] ?? 7);
    try { this.replace(await firstValueFrom(this.http.post<AlertItem>(`/api/alerts/${a.id}/snooze`, { until }))); }
    catch (e) { this.error.set(msg(e)); }
  }
}
