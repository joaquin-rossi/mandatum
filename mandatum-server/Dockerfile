# Built from the root of the project, see docker-compose.yaml
FROM gradle:9.9.4-jdk21 AS build
WORKDIR /src
COPY settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
# Gradle needs every module to exist
COPY mandatum-web/build.gradle.kts mandatum-web/
COPY mandatum-engine mandatum-engine
COPY mandatum-server mandatum-server
RUN --mount=type=cache,target=/home/gradle/.gradle,sharing=locked gradle --no-daemon :mandatum-server:bootJar

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/mandatum-server/build/libs/mandatum-server.jar ./
RUN mkdir -p data/server && chown 1000:1000 data/server
USER 1000:1000
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "mandatum-server.jar"]
