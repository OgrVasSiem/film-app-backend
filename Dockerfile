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

# public-api-m.rustore.ru serves a certificate issued by the Russian Trusted CA,
# which is absent from the stock JDK truststore.
COPY certs/russian_trusted_root_ca.pem /tmp/russian_trusted_root_ca.pem
RUN keytool -importcert -noprompt -trustcacerts \
    -alias russian-trusted-root-ca \
    -cacerts \
    -file /tmp/russian_trusted_root_ca.pem \
    && rm /tmp/russian_trusted_root_ca.pem

RUN groupadd --gid 10001 backend \
    && useradd --uid 10001 --gid backend --no-create-home backend

COPY --from=build --chown=backend:backend \
    /workspace/app/build/install/backend/ /app/

USER backend

EXPOSE 8080

ENTRYPOINT ["/app/bin/backend"]