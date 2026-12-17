# The jar is built by Maven first (`mvn package`, the CI does it): the build needs the contract submodule and
# Docker Hub only gets the result. A JRE image, no root, a read-only file system works (the JVM needs /tmp: a
# volume in the pod).
FROM eclipse-temurin:25-jre-noble

WORKDIR /app
COPY target/service-mailbox.jar app.jar

ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"

USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
