# Built from the root of the project, see docker-compose.yaml
FROM gradle:9.9.4-jdk21 AS build
WORKDIR /src
COPY settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
# Gradle needs every module to exist
COPY mandatum-engine/build.gradle.kts mandatum-engine/
COPY mandatum-server/build.gradle.kts mandatum-server/
COPY mandatum-web mandatum-web
RUN --mount=type=cache,target=/home/gradle/.gradle,sharing=locked gradle --no-daemon :mandatum-web:bootJar

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/mandatum-web/build/libs/mandatum-web.jar ./
USER 1000:1000
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "mandatum-web.jar"]
