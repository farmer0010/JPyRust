plugins {
    `java-library`
    `maven-publish`
    signing
    id("me.champeau.gradle.japicmp") version "0.4.6"
    id("org.cyclonedx.bom") version "3.6.1"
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
    compileOnly("io.opentelemetry:opentelemetry-api:1.69.1")
    compileOnly("org.graalvm.sdk:nativeimage:25.6.5.1")
    testImplementation("org.graalvm.sdk:nativeimage:25.6.5.1")
    testImplementation("io.opentelemetry:opentelemetry-sdk:1.69.1")
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing:1.69.1")
    testImplementation("org.apache.arrow:arrow-vector:20.0.0")
    testImplementation("com.code-intelligence:jazzer-junit:0.30.0")
    testRuntimeOnly("org.apache.arrow:arrow-memory-unsafe:20.0.0")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // One virtual-thread carrier makes a pinned carrier visible (VirtualThreadTest); Java 17 ignores these.
    jvmArgs("-Djdk.virtualThreadScheduler.parallelism=1", "-Djdk.virtualThreadScheduler.maxPoolSize=1")
    jvmArgs("--add-opens=java.base/java.nio=ALL-UNNAMED")
    maxHeapSize = "2g"
    // -PtestJdk=21 runs the tests on that JDK (virtual threads need 21+); the classes still target 17.
    providers.gradleProperty("testJdk").orNull?.let { jdk ->
        javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(jdk.toInt())) })
    }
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
            "Main-Class" to "com.jpyrust.internal.JPyRustCli",
            "Implementation-Title" to "JPyRust",
            "Implementation-Version" to project.version.toString(),
        )
    }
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
    apiBaseline("io.github.farmer0010:jpyrust:$apiBaselineVersion")
}

tasks.register<me.champeau.gradle.japicmp.JapicmpTask>("apiCompat") {
    group = "verification"
    description = "Fails if the public API is not binary compatible with jpyrust $apiBaselineVersion"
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

tasks.named<org.cyclonedx.gradle.CyclonedxDirectTask>("cyclonedxDirectBom") {
    includeConfigs.set(listOf("runtimeClasspath"))
    componentGroup.set("io.github.farmer0010")
    componentName.set("jpyrust")
}

tasks.javadoc {
    exclude("com/jpyrust/internal/**")
    (options as StandardJavadocDocletOptions).apply {
        addBooleanOption("Xdoclint:all", true)
        addBooleanOption("Werror", true)
        addBooleanOption("Xdoclint/package:com.jpyrust", true)
        addStringOption("-source-path", file("src/main/java").path)
    }
}
