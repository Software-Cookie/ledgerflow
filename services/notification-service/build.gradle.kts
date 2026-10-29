plugins {
    id("ledgerflow.service-conventions")
}

description = "Customer e-mails for order outcomes; idempotent, decoupled from SMTP availability."

dependencies {
    implementation(project(":libs:common-events"))
    implementation(project(":libs:inbox-starter"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-mail")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")
}
