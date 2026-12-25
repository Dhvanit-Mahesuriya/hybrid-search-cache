plugins {
    application
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

application {
    mainClass = "hybridcache.server.Main"
    applicationDefaultJvmArgs = listOf("-Xmx1g")
}

// The same PostgreSQL 18.7 as the pipeline tests (D17), now also at run time. No new download: the files are in the cache.
val postgresBinaries = when {
    org.gradle.internal.os.OperatingSystem.current().isWindows -> "embedded-postgres-binaries-windows-amd64"
    org.gradle.internal.os.OperatingSystem.current().isLinux -> "embedded-postgres-binaries-linux-amd64"
    else -> "embedded-postgres-binaries-darwin-arm64v8"
}

dependencies {
    implementation(project(":pipeline"))
    implementation("org.apache.lucene:lucene-core") {
        version { strictly("10.6.1") }
    }
    implementation("org.postgresql:postgresql:42.7.15") // the version in the cache; embedded-postgres asks for 42.7.14
    implementation("io.zonky.test:embedded-postgres:2.2.3") {
        exclude(group = "io.zonky.test.postgres")
    }
    runtimeOnly("io.zonky.test.postgres:$postgresBinaries:18.7.0")

    testImplementation(testFixtures(project(":core")))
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
    // PostgreSQL is unpacked and its database files are written inside the build folder, as in the pipeline tests.
    val postgresDir = layout.buildDirectory.dir("postgres").get().asFile
    val tmp = layout.buildDirectory.dir("test-tmp").get().asFile
    doFirst { tmp.mkdirs() }
    systemProperty("server.postgres.dir", postgresDir.path)
    systemProperty("java.io.tmpdir", tmp.path)
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
