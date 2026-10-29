// Every deployable Spring Boot microservice.
plugins {
    id("ledgerflow.java-conventions")
    id("org.springframework.boot")
}

dependencies {
    add("implementation", project(":libs:observability"))
    add("implementation", "org.springframework.boot:spring-boot-starter-actuator")
    add("runtimeOnly", "io.micrometer:micrometer-registry-prometheus")

    add("testImplementation", project(":libs:test-support"))
    add("testImplementation", "org.springframework.boot:spring-boot-starter-test")
    add("testImplementation", "com.tngtech.archunit:archunit-junit5:1.4.1")
    add("testImplementation", "org.awaitility:awaitility")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("${project.name}.jar")
    // Layered jar: dependencies change rarely, so Docker caches them in their own layer.
    layered { }
}

tasks.named<Jar>("jar") {
    enabled = false
}
