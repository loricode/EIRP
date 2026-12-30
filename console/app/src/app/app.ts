import { afterNextRender, Component, computed, effect, inject, Injector, signal } from '@angular/core';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { filter, skip } from 'rxjs';
import { Live } from './core/live';
import type { Incident, Page } from './core/model';
import { query } from './core/query';
import { Session, type Permission } from './core/session';

const SECTIONS: { path: string; text: string; permission: Permission }[] = [
  { path: '/incidents', text: 'Incidentes', permission: 'incidents:read' },
  { path: '/failures', text: 'Fallos', permission: 'failures:read' },
  { path: '/catalog', text: 'Catálogo', permission: 'catalog:read' },
  { path: '/audit', text: 'Auditoría', permission: 'audit:read' },
];

@Component({
  selector: 'app-root',
  imports: [RouterLink, RouterLinkActive, RouterOutlet],
  templateUrl: './app.html',
})
export class App {
  protected readonly session = inject(Session);
  protected readonly live = inject(Live);
  readonly #injector = inject(Injector);
  protected readonly sections = computed(() => (this.session.name() ? SECTIONS.filter((one) => this.session.can(one.permission)) : []));
  protected readonly summary = computed(() => this.sections().some(({ path }) => path !== '/audit'));
  protected readonly identityClosed = signal(true);
  readonly #open = query<Page<Incident>>({
    path: () => (this.session.name() && this.session.can('incidents:read') ? '/api/v1/incidents?state=OPEN&limit=100' : null),
    types: ['incident'],
  });
  protected readonly openIncidents = computed(() => this.#open.data()?.items.length ?? 0);
  /** Para lectores de pantalla: se lee sin mover el foco. */
  protected readonly announcement = signal('');
  #known: Set<string> | null = null;

  constructor() {
    if (this.session.name()) {
      this.live.start();
    }
    effect(() => {
      const critical = this.#open.data()?.items.filter(({ severity }) => severity === 'CRITICAL');
      if (!critical) {
        return;
      }
      const added = this.#known === null ? [] : critical.filter(({ id }) => !this.#known!.has(id));
      this.#known = new Set([...(this.#known ?? []), ...critical.map(({ id }) => id)]);
      if (added.length > 0) {
        this.announcement.set(`Incidente crítico en ${added.map(({ component }) => component).join(', ')}`);
      }
    });
    inject(Router)
      .events.pipe(
        filter((event) => event instanceof NavigationEnd),
        skip(1),
      )
      // Sin esto, quien usa un lector de pantalla no sabe que cambió de página.
      .subscribe(() => afterNextRender(() => focusTitle(), { injector: this.#injector }));
  }

  protected async logout(): Promise<void> {
    this.live.stop();
    this.identityClosed.set(await this.session.logout());
  }
}

function focusTitle(): void {
  document.querySelector<HTMLElement>('main h1')?.focus();
}
