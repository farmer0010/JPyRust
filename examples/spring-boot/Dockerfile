FROM eclipse-temurin:25-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a
WORKDIR /app
COPY build/libs/app.jar app.jar
COPY python python
RUN java -jar app.jar --spring.main.web-application-type=none
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
