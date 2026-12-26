plugins {
    application
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

// The measurements of M6 (D19). The savings runs use the strategies of the simulator as they are, on the real Lucene
// index. Their classes are package-private, so the runner lives in the same packages (hybridcache.sim and
// hybridcache.search) in this module; the other modules are not changed.
application {
    mainClass = "hybridcache.sim.M6Main"
    applicationDefaultJvmArgs = listOf("-Xmx1500m")
}

// The same PostgreSQL 18.7 as the pipeline and the Rank Lab (D17, D18). No new download: the files are in the cache.
val postgresBinaries = when {
    org.gradle.internal.os.OperatingSystem.current().isWindows -> "embedded-postgres-binaries-windows-amd64"
    org.gradle.internal.os.OperatingSystem.current().isLinux -> "embedded-postgres-binaries-linux-amd64"
    else -> "embedded-postgres-binaries-darwin-arm64v8"
}

dependencies {
    implementation(project(":simulator"))
    implementation(project(":search"))
    implementation(project(":pipeline")) // sections 3 to 6 of D19: the pipeline of M4 as the Rank Lab runs it
    implementation("org.postgresql:postgresql:42.7.15")
    implementation("io.zonky.test:embedded-postgres:2.2.3") {
        exclude(group = "io.zonky.test.postgres")
    }
    runtimeOnly("io.zonky.test.postgres:$postgresBinaries:18.7.0")
    implementation("org.apache.lucene:lucene-core") {
        version { strictly("10.6.1") }
    }

    testImplementation(testFixtures(project(":core")))
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

// The test on 10,000 real ESCI products needs the files in ../data, which are not in Git (D16), so it is not part of
// `test` (GitHub has no such files). Run it with: ./gradlew :measure:esciTest
tasks.test {
    useJUnitPlatform {
        excludeTags("esci")
    }
    maxHeapSize = "1g"
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

val esciTest by tasks.registering(Test::class) {
    description = "The helper against a full search at every read, on 10,000 real ESCI products (D19, check a)."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("esci")
    }
    maxHeapSize = "2g"
    // -PesciData=<folder> for a copy of the repository that is not beside ../data (the planted-bug runs).
    systemProperty("esci.data", providers.gradleProperty("esciData").getOrElse(rootProject.file("../data").absolutePath))
    jvmArgs("-Djava.io.tmpdir=" + layout.buildDirectory.dir("test-tmp").get().asFile.absolutePath)
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
