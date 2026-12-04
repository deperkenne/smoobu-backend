
FROM maven:3.9-eclipse-temurin-24 AS build
WORKDIR /src
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY src ./src
 # build .jar file
RUN --mount=type=cache,target=/root/.m2 mvn -B -q package -DskipTests \
 && cp target/*.jar application.jar

FROM eclipse-temurin:24-jre-alpine AS extract
WORKDIR /builder
COPY entrypoint.sh .
COPY --from=build /src/application.jar .
# Make the init script executable (Git on Windows does not preserve the exec bit)
RUN chmod 755 /builder/entrypoint.sh
# The application never runs as root: an unprivileged user is enough
USER 1001:1001
EXPOSE 8094
# MaxRAMPercentage: the JVM sizes its heap according to the container memory limit
ENTRYPOINT ["/builder/entrypoint.sh"]
CMD ["java", "-XX:MaxRAMPercentage=75", "-jar", "application.jar"]
