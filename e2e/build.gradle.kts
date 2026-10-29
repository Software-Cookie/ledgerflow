plugins {
    id("ledgerflow.java-conventions")
}

description = "End-to-end + chaos tests: the real service jars as separate JVMs behind the real gateway."

dependencies {
    testImplementation(project(":libs:test-support"))
    testImplementation(project(":libs:common-events"))
    testImplementation("com.fasterxml.jackson.core:jackson-databind")
    testImplementation("org.springframework:spring-jdbc")
    testRuntimeOnly("ch.qos.logback:logback-classic")
}

val services = listOf("api-gateway", "order-service", "inventory-service", "payment-service",
    "ledger-service", "notification-service", "query-service")

// Plain `test` stays fast (nothing here); the heavy suite runs with ./gradlew :e2e:e2eTest
tasks.named<Test>("test") {
    enabled = false
}

val e2eTest by tasks.registering(Test::class) {
    description = "Boots all services from their boot jars and runs the end-to-end and chaos scenarios."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    services.forEach { dependsOn(":services:$it:bootJar") }
    systemProperty("ledgerflow.e2e.root", rootDir.absolutePath)
    systemProperty("ledgerflow.e2e.results", layout.buildDirectory.dir("e2e-results").get().asFile.absolutePath)
    (findProperty("e2eOrders") as String?)?.let { systemProperty("ledgerflow.e2e.orders", it) }
    maxHeapSize = "1g"
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}
