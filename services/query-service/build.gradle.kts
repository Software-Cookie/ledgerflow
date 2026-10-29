plugins {
    id("ledgerflow.service-conventions")
}

description = "CQRS read model: denormalized order history built from events."

dependencies {
    implementation(project(":libs:common-events"))
    implementation(project(":libs:inbox-starter"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")
}
