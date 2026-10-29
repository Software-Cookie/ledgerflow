plugins {
    id("ledgerflow.library-conventions")
}

description = "Trace-context helpers (OpenTelemetry API, bridged by the Java agent at runtime) and crash hooks."

dependencies {
    api("io.opentelemetry:opentelemetry-api")
    implementation("org.slf4j:slf4j-api")
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("io.micrometer:micrometer-core")
}
