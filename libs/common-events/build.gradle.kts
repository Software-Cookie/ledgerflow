plugins {
    id("ledgerflow.library-conventions")
}

description = "Event contracts shared by all services: envelope, message types, topics, JSON Schemas, Money."

dependencies {
    api("com.fasterxml.jackson.core:jackson-databind")
    api("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation("com.networknt:json-schema-validator:1.5.9")

    testImplementation(project(":libs:test-support"))
    testImplementation("org.testcontainers:redpanda")
    testImplementation("org.testcontainers:junit-jupiter")
}
