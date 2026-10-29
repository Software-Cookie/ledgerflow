plugins {
    id("ledgerflow.library-conventions")
}

description = "Idempotent consumers (inbox), delayed retry topics, dead letter queue with replay."

dependencies {
    api(project(":libs:common-events"))
    implementation(project(":libs:observability"))
    api("org.springframework.boot:spring-boot-starter-jdbc")
    api("org.springframework.kafka:spring-kafka")
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("io.micrometer:micrometer-core")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    compileOnly("org.springframework:spring-webmvc")
    compileOnly("jakarta.servlet:jakarta.servlet-api")
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")

    testImplementation(project(":libs:test-support"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-web")
    testRuntimeOnly("org.postgresql:postgresql")
}
