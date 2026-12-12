# syntax=docker/dockerfile:1
#
# One Dockerfile for all Spring Boot modules of this multi-module Maven project.
# Select the module with the MODULE build argument, e.g.:
#   docker build --build-arg MODULE=account-service -t account-service .

########################  Stage 1: build  ########################
FROM maven:3.10.2-eclipse-temurin-21-noble AS build
ARG MODULE
WORKDIR /workspace

# Maven needs the parent POM and every module POM to resolve the reactor,
# even when building a single module with -pl.
COPY pom.xml .
COPY account-service/pom.xml  account-service/
COPY customer-service/pom.xml customer-service/
COPY gateway-service/pom.xml  gateway-service/
COPY order-service/pom.xml    order-service/
COPY product-service/pom.xml  product-service/
COPY order-event-consumer/pom.xml order-event-consumer/

# Only the selected module's sources: changing one service does not
# invalidate the build cache of the others.
COPY ${MODULE}/src ${MODULE}/src

# The cache mount keeps ~/.m2 between builds (dependencies downloaded once).
# Tests are skipped here: they start Testcontainers, which needs a Docker
# daemon that is not available inside an image build. Run them with `mvn test`.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -pl ${MODULE} -am package -DskipTests \
 && cp ${MODULE}/target/${MODULE}-*.jar /workspace/app.jar

########################  Stage 2: runtime  ########################
FROM eclipse-temurin:21-jre-noble
WORKDIR /app

# Run as an unprivileged user; logback writes to ./logs, so it must be writable.
RUN groupadd --system spring \
 && useradd --system --gid spring --no-create-home spring \
 && mkdir logs && chown spring:spring logs

COPY --from=build --chown=spring:spring /workspace/app.jar app.jar

USER spring
EXPOSE 8080

# Size the heap from the container memory limit instead of host RAM.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"

ENTRYPOINT ["java", "-jar", "app.jar"]
