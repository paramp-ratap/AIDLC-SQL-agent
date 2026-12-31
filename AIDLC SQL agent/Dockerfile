# Learning walkthrough: Multi-stage build: compile React with Node, package the Java application with Maven, then run the JAR using the JRE as a non-root user.
FROM node:22-bookworm-slim AS ui-builder
WORKDIR /build/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/index.html frontend/tsconfig.json frontend/vite.config.ts ./
COPY frontend/src ./src
RUN npm run build

FROM maven:3.9.11-eclipse-temurin-21 AS api-builder
WORKDIR /build/backend
COPY backend/pom.xml ./
COPY backend/src ./src
COPY --from=ui-builder /build/frontend/dist/ ./src/main/resources/static/
RUN mvn -B -ntp -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
RUN groupadd --system fqe && useradd --system --gid fqe --no-create-home fqe
COPY --from=api-builder /build/backend/target/federated-query-engine-0.1.0-SNAPSHOT.jar /app/fqe.jar
COPY infra/cloud/catalog.json /app/catalog.json
USER fqe
ENV FQE_BIND_ADDRESS=0.0.0.0 PORT=10000 FQE_CATALOG_FILE=/app/catalog.json \
    FQE_ACTIVE_LIMIT=1 FQE_QUEUED_LIMIT=4 FQE_IDLE_POLL_MILLIS=1500 \
    FQE_RETENTION_HOURS=24 FQE_DAILY_QUERY_LIMIT=25 FQE_METADATA_POOL_SIZE=4 \
    FQE_METADATA_MIN_IDLE=0 FQE_MODEL_PROVIDER=disabled
EXPOSE 10000
ENTRYPOINT ["java","-Xmx192m","-XX:MaxMetaspaceSize=128m","-XX:ReservedCodeCacheSize=48m","-XX:MaxDirectMemorySize=48m","-Xss512k","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-XX:+ExitOnOutOfMemoryError","-jar","/app/fqe.jar"]
