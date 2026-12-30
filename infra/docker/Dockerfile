# syntax=docker/dockerfile:1
# Imagen común de los servicios Java: docker build --build-arg SERVICE=order-service -f infra/docker/Dockerfile .
FROM eclipse-temurin:21-jdk-alpine AS build
ARG SERVICE
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
COPY contracts contracts
COPY catalog catalog
COPY services services
RUN --mount=type=cache,target=/root/.gradle,sharing=locked \
    ./gradlew ":services:${SERVICE}:bootJar" --no-daemon --console=plain -q \
    && cp "services/${SERVICE}/build/libs/${SERVICE}-"*.jar /app.jar

FROM eclipse-temurin:21-jre-alpine
RUN adduser -D -H app
USER app
COPY --from=build /app.jar /app.jar
# El montículo se calcula a partir del límite de memoria del contenedor.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=50", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app.jar"]
