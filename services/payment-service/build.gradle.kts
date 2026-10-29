plugins {
    id("ledgerflow.service-conventions")
}

description = "Payments: idempotent charges/refunds via a mock provider, Idempotency-Key API, signed webhooks."

dependencies {
    implementation(project(":libs:common-events"))
    implementation(project(":libs:outbox-starter"))
    implementation(project(":libs:inbox-starter"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")
}

tasks.named<JacocoCoverageVerification>("jacocoTestCoverageVerification") {
    violationRules {
        rule {
            element = "PACKAGE"
            includes = listOf("com.ledgerflow.payment.domain", "com.ledgerflow.payment.application")
            limit {
                counter = "LINE"
                minimum = "0.80".toBigDecimal()
            }
        }
    }
}
