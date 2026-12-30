import { Component, input } from '@angular/core';
import { RouterLink } from '@angular/router';

/** Las páginas se piden a partir de un elemento, no por número: así no se repite ni se salta nada si llegan más. */
@Component({
  selector: 'app-pager',
  imports: [RouterLink],
  template: `
    @if (before() || next()) {
      <nav class="pager" aria-label="Páginas">
        @if (before()) {
          <a [routerLink]="[]" [queryParams]="{ before: null }" queryParamsHandling="merge">Volver a los más recientes</a>
        }
        @if (next(); as cursor) {
          <a [routerLink]="[]" [queryParams]="{ before: cursor }" queryParamsHandling="merge">Más antiguos</a>
        }
      </nav>
    }
  `,
})
export class Pager {
  readonly before = input<string>();
  readonly next = input<number | null>();
}
