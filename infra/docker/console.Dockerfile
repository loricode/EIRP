# syntax=docker/dockerfile:1
# Consola de operaciones: la aplicación de Angular y el servidor de Node.js que la entrega.
FROM node:24-alpine AS pages
WORKDIR /src
COPY console/app/package.json console/app/package-lock.json ./
# Sin los scripts de instalación de las bibliotecas: es la vía habitual para ejecutar código ajeno.
RUN --mount=type=cache,target=/root/.npm npm ci --ignore-scripts --no-audit --no-fund
COPY console/app ./
RUN npx ng build

FROM node:24-alpine AS libraries
WORKDIR /src
COPY console/server/package.json console/server/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --omit=dev --ignore-scripts --no-audit --no-fund

FROM node:24-alpine
WORKDIR /app
ENV NODE_ENV=production PAGES_DIRECTORY=/app/pages
COPY --from=libraries /src/node_modules node_modules
COPY console/server/package.json ./
COPY console/server/src src
COPY --from=pages /src/dist/console/browser pages
USER node
# Node.js ejecuta TypeScript directamente. Su memoria debe caber en la del contenedor.
CMD ["node", "--max-old-space-size=112", "src/main.ts"]
