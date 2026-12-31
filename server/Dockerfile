FROM maven:3.10.3-eclipse-temurin-21 AS build
WORKDIR /src/server
COPY api /src/api
COPY server/pom.xml .
COPY server/src src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21.0.13.1_2-jre-noble
WORKDIR /app
COPY --from=build /src/server/target/cubby.jar .
RUN mkdir /app/photos /app/outbound-photos /app/feedback-photos \
    && chown 10001 /app/photos /app/outbound-photos /app/feedback-photos
USER 10001
ENTRYPOINT ["java", "-jar", "cubby.jar"]
