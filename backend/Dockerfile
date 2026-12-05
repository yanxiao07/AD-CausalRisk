# Build the Spring Boot jar with the same JDK used by CI and local development.
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY backend/pom.xml pom.xml
COPY backend/src src
RUN mvn --batch-mode --no-transfer-progress -DskipTests package

# The backend also shells out to research_runtime for the independent validation
# report (research.validation.python). Keep that runtime in this image so a
# container deployment does not silently lose report generation.
FROM eclipse-temurin:21-jre-noble

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        python3 python3-venv python3-pip libgomp1 curl ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY research_runtime/requirements.lock /tmp/requirements.lock
RUN python3 -m venv /opt/venv \
    && /opt/venv/bin/pip install --no-cache-dir --upgrade pip \
    && /opt/venv/bin/pip install --no-cache-dir -r /tmp/requirements.lock \
    && rm -f /tmp/requirements.lock

COPY research_runtime /app/research_runtime
COPY python_service /app/python_service
COPY contracts /app/contracts
COPY --from=build /workspace/target/backend-0.1.0-SNAPSHOT.jar /app/app.jar

RUN groupadd --system app \
    && useradd --system --gid app --uid 10001 --home-dir /app app \
    && mkdir -p /data/model-repository \
    && chown -R app:app /app /data

USER app
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
