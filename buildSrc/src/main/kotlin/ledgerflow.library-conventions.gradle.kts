// Shared libraries (events, outbox, inbox, observability, test-support).
plugins {
    id("ledgerflow.java-conventions")
    `java-library`
}

dependencies {
    // Libraries expose the Spring BOM to consumers so versions stay aligned.
    add("api", platform("org.springframework.boot:spring-boot-dependencies:3.5.16"))
}
