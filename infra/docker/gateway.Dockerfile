FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace
COPY . .
RUN ./gradlew :services:gateway-service:installDist --no-daemon

FROM eclipse-temurin:25-jre
COPY --from=build /workspace/services/gateway-service/build/install/gateway-service /app
EXPOSE 8080
ENTRYPOINT ["/app/bin/gateway-service"]
