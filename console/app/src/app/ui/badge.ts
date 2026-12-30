import { Component, computed, input } from '@angular/core';
import { label } from '../core/labels';

/** Estado, gravedad o salud: siempre con símbolo y texto. */
@Component({
  selector: 'app-badge',
  template: `<span class="badge" [class]="value().tone"><span aria-hidden="true">{{ value().icon }}</span> {{ value().text }}</span>`,
})
export class Badge {
  readonly of = input.required<string>();
  protected readonly value = computed(() => label(this.of()));
}
