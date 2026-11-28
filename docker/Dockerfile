# One image definition for all three services. Build the jars first:
#   ./mvnw -DskipTests package
# then docker compose builds each service with its own JAR argument.
FROM eclipse-temurin:21-jre
ARG JAR
RUN useradd --system --uid 10001 --no-create-home sentinel
WORKDIR /app
COPY ${JAR} /app/app.jar
USER sentinel
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
