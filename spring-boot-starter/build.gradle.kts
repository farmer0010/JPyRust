plugins {
    `java-library`
    `maven-publish`
    signing
    id("me.champeau.gradle.japicmp") version "0.4.6"
}

apply(from = rootProject.file("gradle/publishing.gradle.kts"))

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            groupId = "io.github.farmer0010"
            artifactId = "jpyrust-spring-boot-starter"
            version = project.version.toString()
            from(components["java"])
            pom {
                name.set("JPyRust Spring Boot Starter")
                description.set("Spring Boot auto-configuration, Micrometer timers and an Actuator health check for JPyRust.")
            }
        }
    }
}

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

val springBoot = "org.springframework.boot:spring-boot-dependencies:3.2.1"
val springBoot4 = "org.springframework.boot:spring-boot-dependencies:4.2.0"
val springAi = "2.1.1"

dependencies {
    api(project(":java-api"))
    compileOnly(platform(springBoot))
    annotationProcessor(platform(springBoot))
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
    compileOnly("org.springframework.boot:spring-boot-autoconfigure")
    compileOnly("org.springframework.boot:spring-boot-actuator")
    compileOnly("io.micrometer:micrometer-core")
    compileOnly("com.fasterxml.jackson.core:jackson-annotations")
    compileOnly("org.springframework.boot:spring-boot-health:4.2.1") { isTransitive = false }
    // Optional: JPyRustChatModel. Spring AI 2.x needs Spring Boot 4.
    compileOnly("org.springframework.ai:spring-ai-model:$springAi")

    testImplementation(platform(springBoot))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-actuator")
    testImplementation("io.micrometer:micrometer-core")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

testing {
    suites {
        register<JvmTestSuite>("boot4Test") {
            useJUnitJupiter()
            dependencies {
                implementation(project())
                implementation(platform(springBoot4))
                implementation("org.springframework.boot:spring-boot-starter-test")
                implementation("org.springframework.boot:spring-boot-health")
                implementation("org.springframework.boot:spring-boot-micrometer-metrics")
                implementation("org.springframework.ai:spring-ai-model:$springAi")
            }
        }
    }
}

tasks.named("check") {
    dependsOn(testing.suites.named("boot4Test"))
}

fun apiCompatExcludes(kind: String): List<String> =
    rootProject.file("gradle/api-compat-excludes.properties").readLines()
        .map { it.trim() }
        .filter { it.startsWith("$kind=") }
        .flatMap { it.substringAfter("=").split(",") }
        .map { it.trim() }
        .filter { it.isNotEmpty() }

val apiBaselineVersion = providers.gradleProperty("apiBaseline").get()

val apiBaseline = configurations.create("apiBaseline") {
    isTransitive = false
}

dependencies {
    apiBaseline("io.github.farmer0010:jpyrust-spring-boot-starter:$apiBaselineVersion")
}

tasks.register<me.champeau.gradle.japicmp.JapicmpTask>("apiCompat") {
    group = "verification"
    description = "Fails if the public API is not binary compatible with jpyrust-spring-boot-starter $apiBaselineVersion"
    oldClasspath.from(apiBaseline, configurations.compileClasspath)
    newClasspath.from(tasks.named("jar"), configurations.compileClasspath)
    oldArchives.from(apiBaseline)
    newArchives.from(tasks.named("jar"))
    accessModifier.set("protected")
    onlyBinaryIncompatibleModified.set(true)
    failOnModification.set(true)
    txtOutputFile.set(layout.buildDirectory.file("reports/japicmp/apiCompat.txt"))
    htmlOutputFile.set(layout.buildDirectory.file("reports/japicmp/apiCompat.html"))
    classExcludes.set(apiCompatExcludes("classes"))
    methodExcludes.set(apiCompatExcludes("methods"))
    fieldExcludes.set(apiCompatExcludes("fields"))
}

tasks.javadoc {
    (options as StandardJavadocDocletOptions).apply {
        addBooleanOption("Xdoclint:all", true)
        addBooleanOption("Werror", true)
    }
}
