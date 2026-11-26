# Build stage
FROM eclipse-temurin:25-jdk AS builder
WORKDIR /app

# Copy maven wrapper and pom for dependency caching
COPY mvnw ./
COPY .mvn .mvn
COPY pom.xml ./
RUN chmod +x mvnw
RUN ./mvnw dependency:go-offline -q

# Copy source and build
COPY src ./src
RUN ./mvnw package -q -DskipTests

# Runtime stage
FROM eclipse-temurin:25-jre
WORKDIR /app

# Copy the built jar
COPY --from=builder /app/target/gateway-0.0.1-SNAPSHOT.jar app.jar

# Create data directory for SQLite
RUN mkdir -p /app/data

# Expose gateway port
EXPOSE 8080

# Default bank URL (overridable via environment)
ENV BANK_URL=http://bank:8787
ENV recovery.enabled=false

ENTRYPOINT ["java", "-jar", "app.jar"]
