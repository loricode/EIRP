import { Component } from '@angular/core';
import { RouterLink } from '@angular/router';
import type { CatalogEntry } from '../core/model';
import { query } from '../core/query';
import { Badge } from '../ui/badge';
import { Freshness } from '../ui/freshness';
import { Time } from '../ui/time';

@Component({
  imports: [Badge, Freshness, RouterLink, Time],
  template: `
    <h1 tabindex="-1">Catálogo</h1>
    <app-freshness [of]="catalog" />
    @if (catalog.data(); as page) {
      <div class="table" role="region" aria-label="Componentes" tabindex="0">
        <table>
          <thead><tr><th scope="col">Componente</th><th scope="col">Salud</th><th scope="col">Desde</th><th scope="col">Versión</th><th scope="col">Equipo</th><th scope="col">Qué hace</th></tr></thead>
          <tbody>
            @for (entry of page.items; track entry.component.name) {
              <tr>
                <th scope="row"><a [routerLink]="['/catalog', entry.component.name]">{{ entry.component.name }}</a></th>
                <td><app-badge [of]="entry.health.status" /></td>
                <td><app-time [at]="entry.health.since" /></td>
                <td>{{ entry.version ?? '—' }}</td>
                <td>{{ entry.component.owner }}</td>
                <td class="long">{{ entry.component.description }}</td>
              </tr>
            }
          </tbody>
        </table>
      </div>
    }
  `,
})
export class CatalogPage {
  protected readonly catalog = query<{ items: CatalogEntry[] }>({ path: () => '/api/v1/catalog/components', types: ['component'] });
}
