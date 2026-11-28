FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B package -DskipTests

FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends \
    iputils-ping iproute2 traceroute \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /app/target/netmon-*.jar app.jar
EXPOSE 8099
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

