# syntax=docker/dockerfile:1
# implements: [deployment.containers, T25] — één image: Spring Boot + gebouwde Angular-statics; multi-stage, non-root, basisimages op digest
# Digests zijn dezelfde manifests als op Docker Hub; Renovate houdt ze bij (renovate.json). REGISTRY mag een mirror zijn (DV5).
ARG REGISTRY=docker.io/library
ARG NODE_IMAGE=${REGISTRY}/node:22-alpine@sha256:1314fb30ec37592d5845e5a160d522c0e680972aa534549940b8d73bde88481a
ARG JDK_IMAGE=${REGISTRY}/eclipse-temurin:25-jdk@sha256:eb239215d8ac266fa3bee3a79b24274dcfb53ce7e762d24d2147685435b1aaec
ARG JRE_IMAGE=${REGISTRY}/eclipse-temurin:25-jre@sha256:9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c
# JAR_SOURCE=api bouwt alles in de image; JAR_SOURCE=prebuilt gebruikt backend/build/libs/app.jar (lokaal, waar het bouwen in de container geen netwerk heeft)
ARG JAR_SOURCE=api

FROM ${NODE_IMAGE} AS web
WORKDIR /w/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build && node scripts/csp-check.mjs dist

FROM ${JDK_IMAGE} AS api
WORKDIR /w
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
COPY backend backend
COPY --from=web /w/frontend/dist frontend/dist
RUN ./gradlew --no-daemon -q :backend:bootJar -x test && cp backend/build/libs/app.jar /app.jar

FROM scratch AS prebuilt
COPY backend/build/libs/app.jar /app.jar

FROM ${JAR_SOURCE} AS jar

FROM ${JRE_IMAGE} AS runtime
RUN groupadd --system --gid 10001 voorraad && useradd --system --uid 10001 --gid voorraad --no-create-home --shell /usr/sbin/nologin voorraad
COPY --from=jar --chown=10001:10001 /app.jar /opt/voorraad/app.jar
USER 10001:10001
WORKDIR /opt/voorraad
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "/opt/voorraad/app.jar"]
