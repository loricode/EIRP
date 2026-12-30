import { inject } from '@angular/core';
import { RedirectCommand, Router, type CanActivateFn, type Routes } from '@angular/router';
import { Session, type Permission } from './core/session';

/** No protege los datos, que ya protege cada servicio: evita pedir lo que será rechazado, y lo explica. */
const requires =
  (permission: Permission): CanActivateFn =>
  () =>
    inject(Session).can(permission) ||
    new RedirectCommand(inject(Router).parseUrl('/sin-acceso'), { skipLocationChange: true });

/** Quien solo puede ver la auditoría empieza por ella. */
const startPage: CanActivateFn = () => {
  const session = inject(Session);
  const nothingToSummarize = !(['incidents:read', 'failures:read', 'catalog:read'] as const).some((one) => session.can(one));
  return nothingToSummarize && session.can('audit:read') ? inject(Router).parseUrl('/audit') : true;
};

export const routes: Routes = [
  {
    path: '',
    pathMatch: 'full',
    title: 'Resumen · EIRP',
    canActivate: [startPage],
    loadComponent: () => import('./pages/overview').then((m) => m.Overview),
  },
  {
    path: 'incidents',
    title: 'Incidentes · EIRP',
    canActivate: [requires('incidents:read')],
    loadComponent: () => import('./pages/incidents').then((m) => m.Incidents),
  },
  {
    path: 'incidents/:id',
    title: 'Incidente · EIRP',
    canActivate: [requires('incidents:read')],
    loadComponent: () => import('./pages/incident').then((m) => m.IncidentPage),
  },
  {
    path: 'failures',
    title: 'Fallos · EIRP',
    canActivate: [requires('failures:read')],
    loadComponent: () => import('./pages/failures').then((m) => m.Failures),
  },
  {
    path: 'failures/:id',
    title: 'Fallo · EIRP',
    canActivate: [requires('failures:read')],
    loadComponent: () => import('./pages/failure').then((m) => m.FailurePage),
  },
  {
    path: 'catalog',
    title: 'Catálogo · EIRP',
    canActivate: [requires('catalog:read')],
    loadComponent: () => import('./pages/catalog').then((m) => m.CatalogPage),
  },
  {
    path: 'catalog/:name',
    title: 'Componente · EIRP',
    canActivate: [requires('catalog:read')],
    loadComponent: () => import('./pages/component').then((m) => m.ComponentPage),
  },
  {
    path: 'audit',
    title: 'Auditoría · EIRP',
    canActivate: [requires('audit:read')],
    loadComponent: () => import('./pages/audit').then((m) => m.Audit),
  },
  { path: 'sin-acceso', title: 'Sin acceso · EIRP', loadComponent: () => import('./pages/message').then((m) => m.NoAccess) },
  { path: '**', title: 'No existe · EIRP', loadComponent: () => import('./pages/message').then((m) => m.NotFound) },
];
