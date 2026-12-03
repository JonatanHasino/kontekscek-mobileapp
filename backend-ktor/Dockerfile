FROM gradle:8.12-jdk21 AS build
WORKDIR /app
COPY . .
RUN gradle installDist --no-daemon --stacktrace

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/build/install/kontekscek-backend/ ./
ENV PORT=8080
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
CMD ["bin/kontekscek-backend"]
