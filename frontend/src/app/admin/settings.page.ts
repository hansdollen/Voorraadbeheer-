// implements: [S7, A17, A18, A19, A20, A21, A26, A29, A30, AC66, AC136, ux.error_ux.P2, ux.error_ux.P1, ux.a11y, T23, T39] — instellingen en gebruikers
import { Component, ElementRef, OnInit, computed, effect, inject, signal, viewChild } from '@angular/core';
import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';
import type { components } from '../api/schema';
import { AuthService } from '../auth/auth.service';
import { errorMessage } from '../api/http-errors';
import { formatDateOnly, formatDateTime } from '../shared/datetime';
import { AUDIT_LABELS, auditLabel } from './audit-labels';
import { parseAliases, validateInvite, validateSettings } from './admin-model';
import { ExportSection } from './export.section';

type S = components['schemas'];
type UserView = S['UserView'];
type SupplierView = S['SupplierView'];
type CategoryView = S['CategoryView'];
type AuditItem = S['AuditItem'];
const STATUS_LABEL: Record<string, string> = { active: 'Actief', invited: 'Uitgenodigd', deactivated: 'Gedeactiveerd' };
const ROLE_LABEL: Record<string, string> = { R1: 'Praktijkhouder', R2: 'Assistent' };
const msg = (e: unknown) => (e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');

@Component({
  selector: 'app-settings',
  template: `
    <main class="settings">
      <h1>Instellingen</h1>
      @if (notice()) { <p role="status" class="notice">{{ notice() }}</p> }
      @if (error()) { <p role="alert" class="error">{{ error() }}</p> }

      <section aria-labelledby="h-me">
        <h2 id="h-me">Mijn gegevens</h2>
        <form (submit)="$event.preventDefault(); saveMe()" novalidate>
          <label for="me-name">Naam</label>
          <input id="me-name" maxlength="200" [value]="meName()" (input)="meName.set(val($event))" />
          <label class="check"><input id="me-notify" type="checkbox" [checked]="meNotify()" (change)="meNotify.set(checked($event))" /> Meldingen per e-mail ontvangen</label>
          <div><button type="submit" [disabled]="busy()">Gegevens opslaan</button></div>
        </form>
      </section>

      <section aria-labelledby="h-set">
        <h2 id="h-set">Praktijkinstellingen</h2>
        @if (!isOwner()) { <p class="muted">Alleen de praktijkhouder kan de instellingen wijzigen.</p> }
        <form (submit)="$event.preventDefault(); saveSettings()" novalidate>
          <label for="lead">Standaard levertijd (dagen)</label>
          <input id="lead" inputmode="numeric" [disabled]="!isOwner()" [value]="lead()" (input)="lead.set(val($event))"
                 [attr.aria-invalid]="!!setErr()['lead']" aria-describedby="lead-fout" />
          <span class="field-error" id="lead-fout">{{ setErr()['lead'] }}</span>
          <label for="safety">Standaard veiligheidsmarge (dagen)</label>
          <input id="safety" inputmode="numeric" [disabled]="!isOwner()" [value]="safety()" (input)="safety.set(val($event))"
                 [attr.aria-invalid]="!!setErr()['safety']" aria-describedby="safety-fout" />
          <span class="field-error" id="safety-fout">{{ setErr()['safety'] }}</span>
          <label for="time">Tijdstip dagelijkse melding (uu:mm)</label>
          <input id="time" inputmode="numeric" [disabled]="!isOwner()" [value]="time()" (input)="time.set(val($event))"
                 [attr.aria-invalid]="!!setErr()['time']" aria-describedby="time-fout" />
          <span class="field-error" id="time-fout">{{ setErr()['time'] }}</span>
          @if (isOwner()) { <div><button type="submit" [disabled]="busy()">Opslaan</button></div> }
        </form>
      </section>

      @if (isOwner()) {
        <section aria-labelledby="h-users">
          <h2 id="h-users">Gebruikers</h2>
          <div class="table-scroll">
          <table class="users">
            <caption class="visually-hidden">Gebruikers van de praktijk</caption>
            <thead><tr><th scope="col">Naam</th><th scope="col">E-mail</th><th scope="col">Rol</th><th scope="col">Status</th><th scope="col">Laatste login</th><th scope="col">Acties</th></tr></thead>
            <tbody>
              @for (u of users(); track u.id) {
                <tr>
                  <td>{{ u.name }}</td>
                  <td>{{ u.email }}</td>
                  <td>
                    <label class="visually-hidden" [for]="'role-' + u.id">Rol van {{ u.name }}</label>
                    <select [id]="'role-' + u.id" (change)="changeRole(u, $event)">
                      @for (r of roles; track r[0]) { <option [value]="r[0]" [selected]="r[0] === u.role">{{ r[1] }}</option> }
                    </select>
                  </td>
                  <td><span class="chip" [attr.data-tone]="u.status === 'active' ? 'ok' : 'muted'"><span aria-hidden="true">{{ u.status === 'active' ? '✓' : u.status === 'invited' ? '✉' : '⊘' }}</span> {{ statusLabel(u.status) }}</span></td>
                  <td>{{ date(u.lastLoginAt) }}</td>
                  <td>
                    @if (u.status === 'active') { <button type="button" class="secondary" (click)="askDeactivate(u)">Deactiveren</button> }
                    @if (u.status === 'deactivated') { <button type="button" class="secondary" (click)="activate(u)">Activeren</button> }
                  </td>
                </tr>
              }
            </tbody>
          </table>
          </div>
          <form class="invite" (submit)="$event.preventDefault(); invite()" novalidate>
            <h3>Gebruiker uitnodigen</h3>
            <label for="inv-name">Naam</label>
            <input id="inv-name" [value]="invName()" (input)="invName.set(val($event))" [attr.aria-invalid]="!!invErr()['name']" aria-describedby="inv-name-fout" />
            <span class="field-error" id="inv-name-fout">{{ invErr()['name'] }}</span>
            <label for="inv-email">E-mailadres</label>
            <input id="inv-email" type="email" [value]="invEmail()" (input)="invEmail.set(val($event))" [attr.aria-invalid]="!!invErr()['email']" aria-describedby="inv-email-fout" />
            <span class="field-error" id="inv-email-fout">{{ invErr()['email'] }}</span>
            <label for="inv-role">Rol</label>
            <select id="inv-role" (change)="invRole.set(val($event))">
              @for (r of roles; track r[0]) { <option [value]="r[0]" [selected]="r[0] === invRole()">{{ r[1] }}</option> }
            </select>
            @if (invError()) { <p role="alert" class="error">{{ invError() }}</p> }
            <div><button type="submit" [disabled]="busy()">Uitnodigen</button></div>
          </form>
        </section>
      }

      <section aria-labelledby="h-sup">
        <h2 id="h-sup">Leveranciers</h2>
        @for (s of suppliers(); track s.id) {
          <div class="supplier">
            <h3>{{ s.name }} @if (s.vatNumber) { <small class="muted">({{ s.vatNumber }})</small> }</h3>
            <label [for]="'alias-' + s.id">Aliassen (één per regel; helpt bij het herkennen van de leverancier op facturen)</label>
            <textarea [id]="'alias-' + s.id" rows="3" [value]="s.aliases.join('\\n')" (input)="aliasText[s.id] = val($event)"></textarea>
            @if (aliasErr()[s.id]) { <p role="alert" class="error">{{ aliasErr()[s.id] }}</p> }
            <div><button type="button" [disabled]="busy()" (click)="saveAliases(s)">Aliassen opslaan</button></div>
          </div>
        }
        <form class="add" (submit)="$event.preventDefault(); addSupplier()" novalidate>
          <label for="sup-name">Nieuwe leverancier</label>
          <input id="sup-name" maxlength="200" [value]="supName()" (input)="supName.set(val($event))" />
          @if (supError()) { <p role="alert" class="error">{{ supError() }}</p> }
          <div><button type="submit" [disabled]="busy()">Leverancier toevoegen</button></div>
        </form>
      </section>

      <section aria-labelledby="h-cat" class="categories">
        <h2 id="h-cat">Categorieën</h2>
        <ul>
          @for (c of categories(); track c.id) { <li>{{ c.name }} @if (c.system) { <small class="muted">(standaard)</small> }</li> }
        </ul>
        <form class="add" (submit)="$event.preventDefault(); addCategory()" novalidate>
          <label for="cat-name">Nieuwe categorie</label>
          <input id="cat-name" maxlength="100" [value]="catName()" (input)="catName.set(val($event))" />
          @if (catError()) { <p role="alert" class="error">{{ catError() }}</p> }
          <div><button type="submit" [disabled]="busy()">Categorie toevoegen</button></div>
        </form>
      </section>

      <app-export-section [owner]="isOwner()" />

      @if (isOwner()) {
        <section aria-labelledby="h-act">
          <h2 id="h-act">Activiteit</h2>
          <label for="act-filter">Filter op actie</label>
          <select id="act-filter" (change)="setAction($event)">
            <option value="">Alle acties</option>
            @for (a of actionOptions; track a[0]) { <option [value]="a[0]" [selected]="a[0] === action()">{{ a[1] }}</option> }
          </select>
          @if (activity().length === 0) {
            <p class="activity-empty">Geen activiteit gevonden.</p>
          } @else {
            <div class="table-scroll">
            <table class="activity">
              <caption class="visually-hidden">Activiteit, nieuwste eerst</caption>
              <thead><tr><th scope="col">Wanneer</th><th scope="col">Wie</th><th scope="col">Wat</th></tr></thead>
              <tbody>
                @for (a of activity(); track a.id) {
                  <tr><td>{{ dateTime(a.at) }}</td><td>{{ a.userName ?? 'Systeem' }}</td><td>{{ label(a.action) }}</td></tr>
                }
              </tbody>
            </table>
            </div>
            <nav class="pager" aria-label="Paginering activiteit">
              <button type="button" [disabled]="actPage() === 0" (click)="gotoAct(actPage() - 1)">Vorige</button>
              <span>Pagina {{ actPage() + 1 }} van {{ actPages() }}</span>
              <button type="button" [disabled]="actPage() + 1 >= actPages()" (click)="gotoAct(actPage() + 1)">Volgende</button>
            </nav>
          }
        </section>
      }

      @if (confirm(); as u) {
        <div class="backdrop">
          <div class="dialog" role="dialog" aria-modal="true" aria-labelledby="dlg-title" (keydown.escape)="confirm.set(null)">
            <h2 id="dlg-title">{{ u.name }} deactiveren</h2>
            <p>{{ u.name }} kan niet meer inloggen. Bestaande gegevens blijven bewaard en je kunt de gebruiker later weer activeren.</p>
            @if (confirmError()) { <p role="alert" class="error">{{ confirmError() }}</p> }
            <div class="dialog-actions">
              <button type="button" #first class="danger" [disabled]="busy()" (click)="deactivate(u)">Deactiveren</button>
              <button type="button" class="secondary" (click)="confirm.set(null)">Annuleren</button>
            </div>
          </div>
        </div>
      }
    </main>
  `,
  imports: [ExportSection],
})
export class SettingsPage implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);
  readonly isOwner = computed(() => this.auth.session()?.role === 'R1');
  readonly roles = Object.entries(ROLE_LABEL);
  readonly actionOptions = Object.entries(AUDIT_LABELS);
  readonly statusLabel = (s: string) => STATUS_LABEL[s] ?? s;
  readonly date = formatDateOnly;
  readonly dateTime = formatDateTime;
  readonly label = auditLabel;

  readonly notice = signal<string | null>(null);
  readonly error = signal<string | null>(null);
  readonly busy = signal(false);

  readonly meName = signal('');
  readonly meNotify = signal(true);
  readonly lead = signal('');
  readonly safety = signal('');
  readonly time = signal('');
  readonly setErr = signal<Record<string, string>>({});

  readonly users = signal<UserView[]>([]);
  readonly invName = signal('');
  readonly invEmail = signal('');
  readonly invRole = signal('R2');
  readonly invErr = signal<Record<string, string>>({});
  readonly invError = signal<string | null>(null);
  readonly confirm = signal<UserView | null>(null);
  readonly confirmError = signal<string | null>(null);

  readonly suppliers = signal<SupplierView[]>([]);
  aliasText: Record<string, string> = {};
  readonly aliasErr = signal<Record<string, string>>({});
  readonly supName = signal('');
  readonly supError = signal<string | null>(null);

  readonly categories = signal<CategoryView[]>([]);
  readonly catName = signal('');
  readonly catError = signal<string | null>(null);

  readonly activity = signal<AuditItem[]>([]);
  readonly actPage = signal(0);
  readonly actPages = signal(1);
  readonly action = signal('');

  readonly first = viewChild<ElementRef<HTMLElement>>('first');

  constructor() {
    effect(() => { if (this.confirm()) queueMicrotask(() => this.first()?.nativeElement.focus()); });
  }

  val(e: Event): string { return (e.target as HTMLInputElement).value; }
  checked(e: Event): boolean { return (e.target as HTMLInputElement).checked; }

  ngOnInit(): void {
    void this.loadAll();
  }

  private async loadAll(): Promise<void> {
    const get = <T>(url: string) => firstValueFrom(this.http.get<T>(url));
    try {
      const owner = this.isOwner();
      const ownerCalls = owner ? Promise.all([get<UserView[]>('/api/users'), this.loadActivity()]) : null;
      ownerCalls?.catch(() => undefined);
      const [me, settings, suppliers, categories] = await Promise.all([get<UserView>('/api/me'), get<S['SettingsView']>('/api/settings'), get<SupplierView[]>('/api/suppliers'), get<CategoryView[]>('/api/categories')]);
      this.meName.set(me.name);
      this.meNotify.set(me.notifyEmail);
      this.lead.set(String(settings.defaultLeadTimeDays));
      this.safety.set(String(settings.defaultSafetyDays));
      this.time.set(settings.notifyTime);
      this.suppliers.set(suppliers);
      this.categories.set(categories);
      if (ownerCalls) this.users.set((await ownerCalls)[0]);
    } catch (e) {
      this.error.set(msg(e));
    }
  }

  /** Eén mutatie tegelijk; melding of fout bovenaan. */
  private async run(fn: () => Promise<void>, onError?: (m: string) => void): Promise<void> {
    this.busy.set(true);
    this.notice.set(null);
    this.error.set(null);
    try {
      await fn();
    } catch (e) {
      (onError ?? ((m) => this.error.set(m)))(msg(e));
    } finally {
      this.busy.set(false);
    }
  }

  saveMe(): Promise<void> {
    return this.run(async () => {
      const u = await firstValueFrom(this.http.patch<UserView>('/api/me', { name: this.meName().trim(), notifyEmail: this.meNotify() }));
      this.meName.set(u.name);
      this.notice.set('Gegevens opgeslagen');
    });
  }

  saveSettings(): Promise<void> {
    const r = validateSettings({ lead: this.lead(), safety: this.safety(), time: this.time() });
    this.setErr.set(r.ok ? {} : r.errors);
    if (!r.ok) return Promise.resolve();
    return this.run(async () => {
      const s = await firstValueFrom(this.http.put<S['SettingsView']>('/api/settings', r.value));
      this.lead.set(String(s.defaultLeadTimeDays));
      this.safety.set(String(s.defaultSafetyDays));
      this.time.set(s.notifyTime);
      this.notice.set('Instellingen opgeslagen');
    });
  }

  private replaceUser(u: UserView): void {
    this.users.update((l) => l.map((x) => (x.id === u.id ? u : x)));
  }

  invite(): Promise<void> {
    const r = validateInvite({ name: this.invName(), email: this.invEmail(), role: this.invRole() });
    this.invErr.set(r.ok ? {} : r.errors);
    this.invError.set(null);
    if (!r.ok) return Promise.resolve();
    return this.run(async () => {
      const u = await firstValueFrom(this.http.post<UserView>('/api/users', r.value));
      this.users.update((l) => [...l, u]);
      this.invName.set('');
      this.invEmail.set('');
      this.notice.set(`Uitnodiging verstuurd naar ${u.email}`);
    }, (m) => this.invError.set(m));
  }

  changeRole(u: UserView, e: Event): Promise<void> {
    const role = this.val(e);
    if (role === u.role) return Promise.resolve();
    return this.run(async () => {
      this.replaceUser(await firstValueFrom(this.http.patch<UserView>(`/api/users/${u.id}`, { role })));
      this.notice.set(`Rol van ${u.name} gewijzigd`);
    }, (m) => {
      this.error.set(m);
      void firstValueFrom(this.http.get<UserView[]>('/api/users')).then((l) => this.users.set(l)).catch(() => undefined);
    });
  }

  askDeactivate(u: UserView): void {
    this.confirmError.set(null);
    this.confirm.set(u);
  }

  deactivate(u: UserView): Promise<void> {
    return this.run(async () => {
      this.replaceUser(await firstValueFrom(this.http.patch<UserView>(`/api/users/${u.id}`, { status: 'deactivated' })));
      this.confirm.set(null);
      this.notice.set(`${u.name} is gedeactiveerd`);
    }, (m) => this.confirmError.set(m));
  }

  activate(u: UserView): Promise<void> {
    return this.run(async () => {
      this.replaceUser(await firstValueFrom(this.http.patch<UserView>(`/api/users/${u.id}`, { status: 'active' })));
      this.notice.set(`${u.name} is geactiveerd`);
    });
  }

  saveAliases(s: SupplierView): Promise<void> {
    const text = this.aliasText[s.id] ?? s.aliases.join('\n');
    const r = parseAliases(text);
    this.aliasErr.update((e) => ({ ...e, [s.id]: r.ok ? '' : r.error }));
    if (!r.ok) return Promise.resolve();
    return this.run(async () => {
      const u = await firstValueFrom(this.http.patch<SupplierView>(`/api/suppliers/${s.id}`, { aliases: r.value }));
      this.suppliers.update((l) => l.map((x) => (x.id === u.id ? u : x)));
      delete this.aliasText[s.id];
      this.notice.set(`Aliassen van ${u.name} opgeslagen`);
    }, (m) => this.aliasErr.update((e) => ({ ...e, [s.id]: m })));
  }

  addSupplier(): Promise<void> {
    const name = this.supName().trim();
    this.supError.set(null);
    if (!name) { this.supError.set('Vul een naam in'); return Promise.resolve(); }
    return this.run(async () => {
      const s = await firstValueFrom(this.http.post<SupplierView>('/api/suppliers', { name }));
      this.suppliers.update((l) => [...l, s]);
      this.supName.set('');
      this.notice.set(`${s.name} toegevoegd`);
    }, (m) => this.supError.set(m));
  }

  addCategory(): Promise<void> {
    const name = this.catName().trim();
    this.catError.set(null);
    if (!name) { this.catError.set('Vul een naam in'); return Promise.resolve(); }
    return this.run(async () => {
      const c = await firstValueFrom(this.http.post<CategoryView>('/api/categories', { name }));
      this.categories.update((l) => [...l, c]);
      this.catName.set('');
      this.notice.set(`Categorie ${c.name} toegevoegd`);
    }, (m) => this.catError.set(m));
  }

  setAction(e: Event): void {
    this.action.set(this.val(e));
    this.actPage.set(0);
    void this.loadActivity();
  }

  gotoAct(p: number): void {
    this.actPage.set(p);
    void this.loadActivity();
  }

  private async loadActivity(): Promise<void> {
    let params = new HttpParams().set('page', this.actPage());
    if (this.action()) params = params.set('action', this.action());
    try {
      const p = await firstValueFrom(this.http.get<S['AuditPage']>('/api/audit', { params }));
      this.activity.set(p.items);
      this.actPages.set(Math.max(1, Math.ceil(p.total / p.size)));
    } catch (e) {
      this.error.set(msg(e));
    }
  }
}
