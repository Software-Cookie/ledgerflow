// Shared settings for every Java module: Java 21 bytecode, Spring BOMs, JUnit 5, JaCoCo.
plugins {
    java
    jacoco
}

group = "com.ledgerflow"
version = (findProperty("ledgerflowVersion") as String?) ?: "0.1.0"

repositories {
    mavenCentral()
}


tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:unchecked", "-Xlint:deprecation"))
}

val springBootVersion = "3.5.16"
val springCloudVersion = "2025.0.3"

dependencies {
    // Version alignment for every configuration (implementation, test, annotation processing).
    val boms = listOf(
        "org.springframework.boot:spring-boot-dependencies:$springBootVersion",
        "org.springframework.cloud:spring-cloud-dependencies:$springCloudVersion",
    )
    boms.forEach { bom ->
        add("implementation", platform(bom))
        add("testImplementation", platform(bom))
        add("annotationProcessor", platform(bom))
        add("testRuntimeOnly", platform(bom))
    }

    add("testImplementation", "org.junit.jupiter:junit-jupiter")
    add("testImplementation", "org.assertj:assertj-core")
    add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    maxParallelForks = 1
    jvmArgs("-XX:+EnableDynamicAgentLoading", "-Xshare:off")
    systemProperty("user.timezone", "UTC")
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = (findProperty("showTestOutput") as String?) == "true"
    }
    finalizedBy(tasks.named("jacocoTestReport"))
}

jacoco {
    toolVersion = "0.8.13"
}

tasks.named<JacocoReport>("jacocoTestReport") {
    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(true)
    }
}
