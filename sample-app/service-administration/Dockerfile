# The jar is built by Maven first (`mvn package`, the CI does it): the build needs the contract submodule and
# Docker Hub only gets the result. A JRE image, no root, a read-only file system works (the JVM needs /tmp: a
# volume in the pod; the files of the runs go to /data: a volume as well).
FROM eclipse-temurin:25-jre-noble

WORKDIR /app
COPY target/service-administration.jar app.jar
RUN mkdir -p /data && chown 10001:10001 /data

ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError" \
    ADMINISTRATION_DATA_DIR=/data

USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
