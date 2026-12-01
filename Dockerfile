
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY src ./src
 # build .jar file
RUN --mount=type=cache,target=/root/.m2 mvn -B -q package -DskipTests \
 && cp target/*.jar application.jar

FROM eclipse-temurin:21-jre-alpine AS extract
WORKDIR /builder
COPY entrypoint.sh .
COPY --from=build /src/application.jar .
# L'application ne tourne jamais en root : un utilisateur sans privilèges suffit
USER 1001:1001
EXPOSE 8094
# MaxRAMPercentage : la JVM adapte sa mémoire à la limite du conteneur
# script d'initialisation
ENTRYPOINT ["entrypoint.sh"]
CMD ["java", "-XX:MaxRAMPercentage=75", "-jar", "application.jar"]
