plugins {
    id("ledgerflow.library-conventions")
}

description = "Transactional outbox: write events in the business transaction, relay them to Kafka in order."

dependencies {
    api(project(":libs:common-events"))
    implementation(project(":libs:observability"))
    api("org.springframework.boot:spring-boot-starter-jdbc")
    api("org.springframework.kafka:spring-kafka")
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("io.micrometer:micrometer-core")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")

    testImplementation(project(":libs:test-support"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.postgresql:postgresql")
}
