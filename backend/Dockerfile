FROM maven:3.9-eclipse-temurin-25 AS source
WORKDIR /workspace
COPY pom.xml .
COPY checkstyle.xml .
RUN mvn -B dependency:go-offline
COPY src src

FROM source AS test
COPY test-entrypoint.sh /usr/local/bin/staff-test-entrypoint
ENTRYPOINT ["sh", "/usr/local/bin/staff-test-entrypoint"]
CMD ["mvn", "-B", "verify"]

FROM source AS build
RUN mvn -B -DskipTests package

FROM eclipse-temurin:25-jre AS runtime
WORKDIR /app
COPY --from=build /workspace/target/cruise-portal-0.0.1-SNAPSHOT.jar app.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
