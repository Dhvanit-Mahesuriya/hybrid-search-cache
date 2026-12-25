plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

// PostgreSQL server binaries for the tests (D17). Only the ones for this machine are downloaded.
val postgresBinaries = when {
    org.gradle.internal.os.OperatingSystem.current().isWindows -> "embedded-postgres-binaries-windows-amd64"
    org.gradle.internal.os.OperatingSystem.current().isLinux -> "embedded-postgres-binaries-linux-amd64"
    else -> "embedded-postgres-binaries-darwin-arm64v8"
}

dependencies {
    api(project(":search"))
    implementation("org.apache.lucene:lucene-core") {
        version { strictly("10.6.1") }
    }
    implementation("org.postgresql:postgresql:42.7.15")

    testImplementation(testFixtures(project(":core")))
    testImplementation("io.zonky.test:embedded-postgres:2.2.3") {
        // Its default binaries are PostgreSQL 14 for four systems. One newer set is added below.
        exclude(group = "io.zonky.test.postgres")
    }
    testRuntimeOnly("io.zonky.test.postgres:$postgresBinaries:18.7.0")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "1g"
    // The server is unpacked and its database files are written here, inside the build folder.
    val postgresDir = layout.buildDirectory.dir("postgres").get().asFile
    val tmp = layout.buildDirectory.dir("test-tmp").get().asFile
    doFirst { tmp.mkdirs() }
    systemProperty("pipeline.postgres.dir", postgresDir.path)
    systemProperty("java.io.tmpdir", tmp.path)
    // More crashes: ./gradlew :pipeline:test --tests '*CrashTest*' -Dcrash.seeds=6
    providers.systemProperty("crash.seeds").orNull?.let { systemProperty("crash.seeds", it) }
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
