# Build the Spring Boot jar with the same JDK used by CI and local development.
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace/backend
COPY backend/pom.xml pom.xml
COPY backend/src src
COPY docs /workspace/docs
RUN mvn --batch-mode --no-transfer-progress -DskipTests package

# The independent report calculator runs with the Python standard library.
FROM eclipse-temurin:21-jre-noble

RUN apt-get update \
    && apt-get install -y --no-install-recommends python3 curl ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY research_runtime /app/research_runtime
COPY python_service /app/python_service
COPY contracts /app/contracts
COPY --from=build /workspace/backend/target/backend-0.1.0-SNAPSHOT.jar /app/app.jar

RUN groupadd --system app \
    && useradd --system --gid app --uid 10001 --home-dir /app app \
    && mkdir -p /data/model-repository \
    && chown -R app:app /app /data

USER app
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
