FROM eclipse-temurin:21-jdk-ubi9-minimal
# utilisateur non root (Sonar S6471) ; logs/ (chemin relatif des services) est le seul répertoire inscriptible
RUN groupadd --system --gid 1001 app \
    && useradd --system --uid 1001 --gid app --create-home app \
    && mkdir -p /app/logs && chown app:app /app/logs
WORKDIR /app
# jar laissé à root : lisible mais non modifiable par le processus
COPY target/eureka-0.0.1-SNAPSHOT.jar eureka.jar
USER app
EXPOSE 8761
ENTRYPOINT ["java", "-jar","eureka.jar"]
