## Why

Toda la recuperación se hace hoy desde la terminal: pedir un token, copiar identificadores y escribir JSON. Nadie atiende así un incidente a las tres de la mañana. Este cambio da al operador una consola en la que ve el fallo en cuanto se registra, entiende a qué afecta y lo recupera.

## What Changes

- Consola web en Angular: resumen, incidentes, fallos, catálogo con su impacto y auditoría. Cada persona ve solo lo que permite su función.
- Desde ella se atienden y cierran incidentes, y se reprocesan o descartan fallos, con su motivo.
- Avisos en tiempo real: la pantalla se actualiza cuando cambia un incidente, un fallo o la salud de un componente. Si los avisos fallan, la consola lo indica y sigue actualizándose por consulta.
- Un servidor en Node.js que entrega la aplicación, guarda la sesión, reenvía las consultas al gateway y reparte los avisos. Los tokens nunca llegan al navegador.
- **BREAKING**: desaparece la obtención de tokens con usuario y contraseña (`grant_type=password`). En la terminal, la persona aprueba el acceso desde su navegador.

Fuera de alcance: registrar órdenes desde la consola, editar el catálogo o la configuración, ver las métricas y trazas dentro de la consola (se enlaza a Grafana), avisos por correo o teléfono, aplicación móvil, varios idiomas, y varias instancias de la consola (etapa 9).

## Capabilities

### New Capabilities

- `console-session`: inicio, renovación y fin de la sesión, y protección de las peticiones del navegador.
- `operator-console`: qué puede ver y hacer cada persona, y cómo se comporta cuando algo falla.
- `live-updates`: avisos de cambios, a quién llegan y qué ocurre si se pierden.

### Modified Capabilities

- `access-control`: la consola es la segunda entrada publicada, y ningún programa recibe la contraseña de una persona.

## Impact

- **Código**: directorio nuevo `console/` con la aplicación (`app`) y su servidor (`server`); en `operations-service`, la publicación de avisos y la comprobación de la consola; el catálogo, el realm de Keycloak, `compose.yaml`, `tests/failure` y la guía de demostración.
- **Datos**: ninguna migración.
- **Dependencias**: Angular 22, TypeScript y las bibliotecas de Node.js que detalla el diseño. Playwright, solo para las pruebas, usa el Edge ya instalado.
- **Configuración**: una contraseña nueva en `.env`, `CONSOLE_CLIENT_SECRET`, y el puerto local 4200.
- **Memoria**: un contenedor más, limitado a 192 MB. El total quedaría por debajo de 5,5 GB de los 7,6 disponibles.
