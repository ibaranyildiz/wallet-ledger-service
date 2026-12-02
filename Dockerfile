# Two stages: the first one builds the jar, the second one only runs it.
# The final image contains the Java runtime and our jar, but no Maven, no source code
# and no build tools, so it is smaller and has less that could be attacked.

# ---- Stage 1: build ----
FROM eclipse-temurin:24-jdk AS build
WORKDIR /app

# Copy only the build files first and download the dependencies.
# Docker caches this layer, so as long as pom.xml does not change,
# the next build skips the download and only compiles our code.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN ./mvnw --batch-mode --quiet dependency:go-offline

COPY src/ src/
# The tests are skipped here because they need Docker (Testcontainers), and Docker
# is not available inside a Docker build. They run in CI before the image is built.
RUN ./mvnw --batch-mode --quiet package -DskipTests

# ---- Stage 2: run ----
FROM eclipse-temurin:24-jre
WORKDIR /app

# Do not run as root: if someone broke into the application,
# they would not get full control of the container.
RUN useradd --system --no-create-home wallet
USER wallet

COPY --from=build /app/target/wallet-ledger-service-0.0.1-SNAPSHOT.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
