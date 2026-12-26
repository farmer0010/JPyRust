FROM eclipse-temurin:17-jre@sha256:7b3f930567d8ba7b2abb76dda6a57a4ee8d626e561358e59913dd10a86284acf
WORKDIR /app
COPY build/libs/app.jar app.jar
COPY python python
RUN java -jar app.jar --spring.main.web-application-type=none
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
