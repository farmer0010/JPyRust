plugins {
    java
    id("me.champeau.jmh") version "0.7.4"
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
    jmh(project(":java-api"))
    jmh("io.grpc:grpc-netty-shaded:1.86.0")
    jmh("io.grpc:grpc-stub:1.86.0")
    jmh("black.ninia:jep:4.4.0")
}

// Jep has no wheels: JepLatencyBenchmark runs only with a hand-built Jep (docs/BENCHMARKS.md).
val jepSitePackages = providers.gradleProperty("jepSitePackages").orNull
val jepPythonHome = providers.gradleProperty("jepPythonHome").orNull

jmh {
    fork.set(1)
    warmupIterations.set(3)
    iterations.set(5)
    warmup.set("2s")
    timeOnIteration.set("2s")
    resultFormat.set("JSON")
    resultsFile.set(layout.buildDirectory.file("results/jmh/results.json"))
    providers.gradleProperty("jmhIncludes").orNull?.let { includes.set(listOf(it)) }
    if (jepSitePackages == null || jepPythonHome == null) {
        excludes.add("JepLatencyBenchmark")
    } else {
        jvmArgsAppend.addAll(
            "-Djpyrust.bench.jepSitePackages=$jepSitePackages",
            "-Djpyrust.bench.pythonHome=$jepPythonHome",
        )
    }
}
