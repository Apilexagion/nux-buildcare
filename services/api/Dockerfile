FROM maven:3.9.11-eclipse-temurin-17@sha256:e4a7ace3dc0d645ed97f8d9ad0b0d3f0b14fa8d150138f27f116d7105a639b82 AS build
WORKDIR /workspace
COPY pom.xml ./
RUN mvn -B -ntp dependency:go-offline
COPY src ./src
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:17-jre-jammy@sha256:fd8fcfc0a08450cb9989b780d5c2d4e62d10d94bb7a0624e41d5431dc09fbaf9
RUN groupadd --system buildcare && useradd --system --gid buildcare --home-dir /app buildcare
WORKDIR /app
COPY --from=build --chown=buildcare:buildcare /workspace/target/buildcare-p0-api-0.1.0-SNAPSHOT.jar ./api.jar
USER buildcare
EXPOSE 18180
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-Dfile.encoding=UTF-8", "-jar", "/app/api.jar"]
