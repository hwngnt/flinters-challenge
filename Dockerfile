# syntax=docker/dockerfile:1

# Stage 1: Build and run unit tests with Maven + JDK 21
FROM maven:3.9.9-eclipse-temurin-21-alpine AS build
WORKDIR /build

COPY pom.xml .
RUN mvn dependency:go-offline -B

COPY src ./src
RUN mvn clean package -B

# Stage 2: Minimal JRE 21 runtime image
FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app

COPY --from=build /build/target/ad-performance-aggregator-1.0.0.jar /app/ad-performance-aggregator.jar

ENTRYPOINT ["java", "-Xmx256m", "-jar", "/app/ad-performance-aggregator.jar"]
CMD ["--help"]
