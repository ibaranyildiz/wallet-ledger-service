# Same two-stage build as the wallet service's Dockerfile: the first stage builds the jar,
# the second one only runs it (no Maven, no source code, not running as root).

# ---- Stage 1: build ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app

# Dependencies first, so Docker can reuse this layer while pom.xml does not change.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN ./mvnw --batch-mode --quiet dependency:go-offline

COPY src/ src/
# The tests need Docker (Testcontainers), so they run in CI, not here.
RUN ./mvnw --batch-mode --quiet package -DskipTests

# ---- Stage 2: run ----
FROM eclipse-temurin:21-jre
WORKDIR /app

RUN useradd --system --no-create-home notification
USER notification

COPY --from=build /app/target/notification-service-0.0.1-SNAPSHOT.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
