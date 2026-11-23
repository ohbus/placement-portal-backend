FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace
COPY . .
RUN ./gradlew :services:platform-access-service:installDist --no-daemon

FROM eclipse-temurin:25-jre
COPY --from=build /workspace/services/platform-access-service/build/install/platform-access-service /app
EXPOSE 8081
ENTRYPOINT ["/app/bin/platform-access-service"]
