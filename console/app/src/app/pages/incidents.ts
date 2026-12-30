import { Component, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import type { Incident, Page } from '../core/model';
import { query } from '../core/query';
import { StateFilter, withFilters } from '../ui/filter';
import { Freshness } from '../ui/freshness';
import { IncidentTable } from '../ui/incident-table';
import { Pager } from '../ui/pager';

@Component({
  imports: [Freshness, IncidentTable, Pager, RouterLink, StateFilter],
  template: `
    <h1 tabindex="-1">Incidentes</h1>
    <div class="filters">
      <app-state-filter [state]="state()" [options]="states" />
      @if (component(); as name) {
        <p>Solo de <strong>{{ name }}</strong>. <a [routerLink]="[]" [queryParams]="{ component: null, before: null }" queryParamsHandling="merge">Ver todos</a></p>
      }
    </div>
    <app-freshness [of]="incidents" />
    @if (incidents.data(); as page) {
      @if (page.items.length > 0) {
        <app-incident-table [incidents]="page.items" />
      } @else {
        <p class="quiet">Ningún incidente con esos filtros.</p>
      }
      <app-pager [before]="before()" [next]="page.next" />
    }
  `,
})
export class Incidents {
  readonly state = input<string>();
  readonly component = input<string>();
  readonly before = input<string>();
  protected readonly states = ['OPEN', 'ACKNOWLEDGED', 'RECOVERED', 'CLOSED'].map((value) => ({ value, label: value }));
  protected readonly incidents = query<Page<Incident>>({
    path: () => withFilters('/api/v1/incidents', { state: this.state(), component: this.component(), before: this.before() }),
    types: ['incident'],
  });
}
