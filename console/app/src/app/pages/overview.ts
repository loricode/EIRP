import { Component, computed, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import type { CatalogEntry, Failure, Incident, Page } from '../core/model';
import { query } from '../core/query';
import { Session } from '../core/session';
import { Badge } from '../ui/badge';
import { Freshness } from '../ui/freshness';
import { IncidentTable } from '../ui/incident-table';

@Component({
  imports: [Badge, Freshness, IncidentTable, RouterLink],
  template: `
    <h1 tabindex="-1">Resumen</h1>
    @if (session.can('incidents:read')) {
      <section aria-labelledby="unclosed">
        <h2 id="unclosed">Incidentes sin cerrar</h2>
        @for (part of parts; track part) {
          <app-freshness [of]="part" />
        }
        @if (unclosed().length > 0) {
          <app-incident-table [incidents]="unclosed()" />
        } @else if (allLoaded()) {
          <p class="quiet">Ninguno.</p>
        }
      </section>
    }
    @if (session.can('failures:read')) {
      <section aria-labelledby="pending">
        <h2 id="pending">Fallos pendientes de decisión</h2>
        <app-freshness [of]="failures" />
        @if (failures.data(); as page) {
          @if (page.items.length > 0) {
            <p><a routerLink="/failures" [queryParams]="{ state: 'OPEN' }" class="figure">{{ page.items.length }}{{ page.next ? ' o más' : '' }}</a> {{ page.items.length === 1 ? 'evento agotó' : 'eventos agotaron' }} sus reintentos.</p>
          } @else {
            <p class="quiet">Ninguno.</p>
          }
        }
      </section>
    }
    @if (session.can('catalog:read')) {
      <section aria-labelledby="health">
        <h2 id="health">Salud de los componentes</h2>
        <app-freshness [of]="catalog" />
        <ul class="cards">
          @for (entry of catalog.data()?.items; track entry.component.name) {
            <li><a [routerLink]="['/catalog', entry.component.name]">{{ entry.component.name }}</a> <app-badge [of]="entry.health.status" /></li>
          }
        </ul>
      </section>
    }
  `,
})
export class Overview {
  protected readonly session = inject(Session);
  protected readonly parts = (['OPEN', 'ACKNOWLEDGED', 'RECOVERED'] as const).map((state) =>
    query<Page<Incident>>({
      path: () => (this.session.can('incidents:read') ? `/api/v1/incidents?state=${state}&limit=100` : null),
      types: ['incident'],
    }),
  );
  /** Un incidente puede cambiar de estado entre una consulta y otra: no debe salir dos veces. */
  protected readonly unclosed = computed(() => [
    ...new Map(this.parts.flatMap((part) => part.data()?.items ?? []).map((incident) => [incident.id, incident])).values(),
  ]);
  protected readonly allLoaded = computed(() => this.parts.every((part) => part.data() !== undefined));
  protected readonly failures = query<Page<Failure>>({
    path: () => (this.session.can('failures:read') ? '/api/v1/failures?state=OPEN&limit=100' : null),
    types: ['failure'],
  });
  protected readonly catalog = query<{ items: CatalogEntry[] }>({
    path: () => (this.session.can('catalog:read') ? '/api/v1/catalog/components' : null),
    types: ['component'],
  });
}
