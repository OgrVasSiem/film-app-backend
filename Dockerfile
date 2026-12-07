FROM eclipse-temurin:21-jdk-jammy AS build

WORKDIR /workspace

COPY . .

RUN sed -i 's/\r$//' gradlew \
    && chmod +x gradlew \
    && ./gradlew --no-daemon :api:test :data:test :app:installDist


FROM eclipse-temurin:21-jre-jammy

WORKDIR /app

# curl is required by the compose healthcheck and is absent from the temurin image.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

RUN groupadd --gid 10001 backend \
    && useradd --uid 10001 --gid backend --no-create-home backend

COPY --from=build --chown=backend:backend \
    /workspace/app/build/install/backend/ /app/

USER backend

EXPOSE 8080

ENTRYPOINT ["/app/bin/backend"]