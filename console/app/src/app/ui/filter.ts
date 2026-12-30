import { Component, inject, input } from '@angular/core';
import { Router } from '@angular/router';
import { label } from '../core/labels';

/** Filtro por estado. Vive en la dirección: se puede compartir y sobrevive a una recarga. */
@Component({
  selector: 'app-state-filter',
  template: `
    <label for="state-filter">Estado</label>
    <select id="state-filter" (change)="choose($event)">
      <option value="" [selected]="!state()">Todos</option>
      @for (option of options(); track option.value) {
        <option [value]="option.value" [selected]="option.value === state()">{{ text(option.label) }}</option>
      }
    </select>
  `,
})
export class StateFilter {
  readonly state = input<string>();
  readonly options = input.required<{ value: string; label: string }[]>();
  readonly #router = inject(Router);

  protected text(value: string): string {
    return label(value).text;
  }

  protected choose(event: Event): void {
    const state = (event.target as HTMLSelectElement).value || null;
    void this.#router.navigate([], { queryParams: { state, before: null }, queryParamsHandling: 'merge' });
  }
}

/** Dirección de una lista con solo los filtros que tienen valor. */
export function withFilters(path: string, filters: Record<string, string | undefined>): string {
  const entries = Object.entries({ ...filters, limit: '50' }).filter((entry): entry is [string, string] => Boolean(entry[1]));
  return `${path}?${new URLSearchParams(entries)}`;
}
