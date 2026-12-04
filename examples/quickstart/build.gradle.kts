plugins {
    application
    id("org.graalvm.buildtools.native") version "1.1.20"
}

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

dependencies {
    implementation(project(":java-api"))
}

application {
    mainClass.set("example.Quickstart")
}

tasks.named<JavaExec>("run") {
    workingDir = projectDir
}

graalvmNative {
    metadataRepository {
        enabled.set(false)
    }
}
