FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src ./src
RUN mvn -q -DskipTests clean package

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S eventos && adduser -S eventos -G eventos
COPY --from=build /build/target/mtn-eventos-*.jar app.jar
USER eventos
ENTRYPOINT ["java", "-jar", "app.jar"]
