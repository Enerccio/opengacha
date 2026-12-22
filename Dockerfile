# The server, or with --build-arg MODULE=opengacha-console the server with the web console:
#   docker build -t opengacha .
FROM eclipse-temurin:25-jdk AS build
ARG MODULE=opengacha-server
WORKDIR /src
COPY . .
RUN ./mvnw -B -q -Pproduction -pl "$MODULE" -am package -DskipTests \
 && cp "$(ls "$MODULE"/target/"$MODULE"-*-exec.jar 2>/dev/null || ls "$MODULE"/target/"$MODULE"-*.jar)" app.jar \
 && java -Djarmode=tools -jar app.jar extract --layers --destination /layers

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 --no-create-home opengacha
WORKDIR /app
# Libraries change less often than the application, so they get layers of their own
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
USER 10001
EXPOSE 8080
# Settings: environment variables, and /app/config/application.yml if there is one (see docs/operations.md)
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "app.jar"]
