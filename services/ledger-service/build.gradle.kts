plugins {
    id("ledgerflow.service-conventions")
}

description = "Double-entry ledger: immutable journal, running balances, reconciliation."

dependencies {
    implementation(project(":libs:common-events"))
    implementation(project(":libs:outbox-starter"))
    implementation(project(":libs:inbox-starter"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")
}

// The ledger is the heart of the system: enforce coverage on its domain and application code.
tasks.named<JacocoCoverageVerification>("jacocoTestCoverageVerification") {
    violationRules {
        rule {
            element = "PACKAGE"
            includes = listOf("com.ledgerflow.ledger.domain", "com.ledgerflow.ledger.application")
            limit {
                counter = "LINE"
                minimum = "0.80".toBigDecimal()
            }
        }
    }
}
