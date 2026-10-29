plugins {
    id("ledgerflow.library-conventions")
}

description = "Shared test infrastructure: Testcontainers singletons, Kafka helpers, child-JVM launcher."

dependencies {
    api(platform("org.springframework.boot:spring-boot-dependencies:3.5.16"))
    api("org.testcontainers:testcontainers")
    api("org.testcontainers:junit-jupiter")
    api("org.testcontainers:postgresql")
    api("org.testcontainers:redpanda")
    api("org.springframework:spring-test")
    api("org.apache.kafka:kafka-clients")
    api("org.postgresql:postgresql")
    api("org.awaitility:awaitility")
    api("org.slf4j:slf4j-api")
    api("com.tngtech.archunit:archunit-junit5:1.4.1")
}
