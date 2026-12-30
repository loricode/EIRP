import { Component, inject, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import type { CatalogEntry, Impact } from '../core/model';
import { query } from '../core/query';
import { Session } from '../core/session';
import { Badge } from '../ui/badge';
import { Freshness } from '../ui/freshness';
import { Time } from '../ui/time';

@Component({
  imports: [Badge, Freshness, RouterLink, Time],
  template: `
    <p class="back"><a routerLink="/catalog">Catálogo</a></p>
    <h1 tabindex="-1">{{ name() }}</h1>
    <app-freshness [of]="entry" />
    @if (entry.data(); as view) {
      <p>{{ view.component.description }}</p>
      <p class="states"><app-badge [of]="view.health.status" /> @if (view.health.since) { desde <app-time [at]="view.health.since" /> }</p>
      <dl class="facts">
        <div><dt>Equipo</dt><dd>{{ view.component.owner }}</dd></div>
        <div><dt>Versión</dt><dd>{{ view.version ?? 'No se conoce' }}</dd></div>
        <div><dt>Guía de actuación</dt><dd><code>{{ view.component.runbook }}</code></dd></div>
      </dl>
      @if (session.can('incidents:read')) {
        <p><a routerLink="/incidents" [queryParams]="{ component: name() }">Sus incidentes</a></p>
      }
      <div class="columns">
        <section aria-labelledby="needs">
          <h2 id="needs">Qué necesita</h2>
          @if (view.component.dependencies.length > 0) {
            <ul class="plain-list">
              @for (one of view.component.dependencies; track one.component) {
                <li><a [routerLink]="['/catalog', one.component]">{{ one.component }}</a>: {{ one.criticality === 'HARD' ? 'imprescindible' : 'sin él funciona con límites' }}</li>
              }
            </ul>
          } @else {
            <p class="quiet">Nada de la plataforma.</p>
          }
        </section>
        <section aria-labelledby="impact">
          <h2 id="impact">Si cae, a quién afecta</h2>
          <app-freshness [of]="impact" />
          @if (impact.data(); as answer) {
            @if (answer.affected.length > 0) {
              <ul class="plain-list">
                @for (one of answer.affected; track one.component) {
                  <li><a [routerLink]="['/catalog', one.component]">{{ one.component }}</a> <app-badge [of]="one.effect" /></li>
                }
              </ul>
            } @else {
              <p class="quiet">A nadie.</p>
            }
          }
        </section>
      </div>
    }
  `,
})
export class ComponentPage {
  readonly name = input.required<string>();
  protected readonly session = inject(Session);
  protected readonly entry = query<CatalogEntry>({
    path: () => `/api/v1/catalog/components/${encodeURIComponent(this.name())}`,
    types: ['component'],
    id: () => this.name(),
  });
  protected readonly impact = query<{ affected: Impact[] }>({
    path: () => `/api/v1/catalog/components/${encodeURIComponent(this.name())}/impact`,
    types: [], // Solo cambia al desplegar otro catálogo.
  });
}
