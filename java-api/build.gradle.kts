plugins {
    `java-library`
    `maven-publish`
    signing
}

apply(from = rootProject.file("gradle/publishing.gradle.kts"))

val jitpack = System.getenv("JITPACK") == "true"

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            groupId = if (jitpack) "com.github.farmer0010" else "io.github.farmer0010"
            artifactId = if (jitpack) "JPyRust" else "jpyrust"
            version = project.version.toString()
            from(components["java"])
            pom {
                name.set("JPyRust")
                description.set("Call CPython from Java through a JVM-managed, crash-isolated worker pool, with Python provisioned automatically.")
            }
        }
    }
}


repositories {
    mavenCentral()
}

dependencies {
    compileOnly("io.opentelemetry:opentelemetry-api:1.68.0")
    testImplementation("io.opentelemetry:opentelemetry-sdk:1.68.0")
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing:1.68.0")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

val generatedResourcesDir = layout.buildDirectory.dir("generated/resources")
val requirementsFile = file("../requirements.txt")
val pythonCoreDir = file("../python-core")

val stageCommonPythonResources = tasks.register<Copy>("stageCommonPythonResources") {
    group = "python"
    description = "Copies ai_worker.py and requirements.txt as plain resources for the Python bootstrap"

    from(pythonCoreDir) { include("ai_worker.py", "jpyrust.py", "extras/*.py", "extras/*.txt") }
    from(requirementsFile.parentFile) { include("requirements.txt") }
    into(generatedResourcesDir.map { it.dir("common") })
}

tasks.named<ProcessResources>("processResources") {
    dependsOn(stageCommonPythonResources)

    exclude("python_dist/**")

    from("../docs/THIRD_PARTY_NOTICES.md") { into("META-INF") }

    from(stageCommonPythonResources.map { it.destinationDir }) {
        include("ai_worker.py", "jpyrust.py", "requirements.txt", "extras/**")
    }
}

tasks.named<Jar>("jar") {
    manifest {
        attributes(
            "Main-Class" to "com.jpyrust.JPyRustCli",
            "Implementation-Title" to "JPyRust",
            "Implementation-Version" to project.version.toString(),
        )
    }
}
