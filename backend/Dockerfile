FROM maven:3.9-eclipse-temurin-25@sha256:93b8a14ea2f412782e4e842651273b4d903e35cc496284f178fbbe2d67d00976 AS source
WORKDIR /workspace
COPY pom.xml .
COPY checkstyle.xml .
RUN mvn -B dependency:go-offline
COPY src src

FROM source AS test
COPY test-entrypoint.sh /usr/local/bin/staff-test-entrypoint
ENTRYPOINT ["sh", "/usr/local/bin/staff-test-entrypoint"]
CMD ["mvn", "-B", "verify"]

# The demo seeder (F-10 contract, Decision 10). Test code only. The runtime image does not contain it.
FROM source AS fixtures-build
RUN mvn -B test-compile dependency:copy-dependencies -DoutputDirectory=/opt/fixture-libs

FROM eclipse-temurin:25-jre@sha256:9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c AS fixtures
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get upgrade -y && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=fixtures-build /workspace/target/test-classes test-classes
COPY --from=fixtures-build /workspace/target/classes classes
COPY --from=fixtures-build /opt/fixture-libs libs
USER 10001:10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=25", "-cp", "test-classes:classes:libs/*", "com.cruiseportal.demo.DemoSeeder"]

FROM source AS build
RUN mvn -B -DskipTests package

FROM eclipse-temurin:25-jre@sha256:9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c AS runtime
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get upgrade -y && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /workspace/target/cruise-portal-0.0.1-SNAPSHOT.jar app.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70.0", "-XX:+ExitOnOutOfMemoryError", "-jar", "app.jar"]
