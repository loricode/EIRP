import { Component } from '@angular/core';
import { RouterLink } from '@angular/router';

@Component({
  imports: [RouterLink],
  template: `
    <h1 tabindex="-1">No tienes acceso a esta sección</h1>
    <p>Tu función no incluye el permiso necesario. Si crees que debería, pídelo a quien administra los usuarios.</p>
    <p><a routerLink="/">Ir al inicio</a></p>
  `,
})
export class NoAccess {}

@Component({
  imports: [RouterLink],
  template: `
    <h1 tabindex="-1">Esta página no existe</h1>
    <p><a routerLink="/">Ir al inicio</a></p>
  `,
})
export class NotFound {}
