# Kafka Connect with Debezium (the source connector and the JDBC sink are in the image) plus the plugin that lets the
# JDBC driver sign in to Azure Database for PostgreSQL with a Microsoft Entra token (workload identity of the pod).
# A jar that the image already has is not added a second time (a second version of the same library next to the one of
# the connector is how a class loader goes wrong). The check is "in either place": a plain `ls a b` fails when one of the two is
# missing, which added jackson-databind to the plugin and ended the sink with "Jdk8Module not a subtype".
FROM maven:3.9-eclipse-temurin-21 AS plugin
COPY pom.xml /build/pom.xml
RUN mvn -q -f /build/pom.xml dependency:copy-dependencies -DoutputDirectory=/out -DincludeScope=runtime

FROM quay.io/debezium/connect:3.7.1.Final
USER root
COPY --from=plugin /out /tmp/azure
RUN set -eu; \
    target=/kafka/connect/debezium-connector-jdbc; \
    for jar in /tmp/azure/*.jar; do \
      name="$(basename "$jar" .jar | sed -E 's/-[0-9][0-9A-Za-z._-]*$//')"; \
      if [ -n "$(ls "$target/$name"-[0-9]*.jar /kafka/libs/"$name"-[0-9]*.jar 2>/dev/null)" ]; then \
        echo "skip $name (already there)"; \
      else \
        cp "$jar" "$target/"; echo "add  $name"; \
      fi; \
    done; \
    rm -rf /tmp/azure
USER kafka
