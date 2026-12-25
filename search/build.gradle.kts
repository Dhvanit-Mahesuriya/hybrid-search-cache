plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

dependencies {
    api(project(":core"))
    // Exactly this version: the methods that freeze the statistics are marked experimental (D16).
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

tasks.register<JavaExec>("smallCatalogueDrift") {
    description = "Decision B (D16) on the small catalogue. Needs a committed version."
    mainClass = "hybridcache.search.SmallCatalogueDrift"
    classpath = sourceSets.main.get().runtimeClasspath
    workingDir = rootDir
    args("runs/m3/drift-small")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "1g"
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
