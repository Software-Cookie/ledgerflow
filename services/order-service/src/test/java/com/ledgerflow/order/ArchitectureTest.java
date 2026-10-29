package com.ledgerflow.order;

import com.ledgerflow.testsupport.ArchitectureRules;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class ArchitectureTest {

    private final com.tngtech.archunit.core.domain.JavaClasses classes = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.ledgerflow.order");

    @Test
    void followsLedgerFlowArchitectureRules() {
        ArchitectureRules.checkAll(classes, "com.ledgerflow.order");
    }

    @Test
    void sagaEngineIsGenericAndKnowsNothingAboutOrders() {
        noClasses().that().resideInAPackage("..order.saga..")
                .should().dependOnClassesThat().resideInAnyPackage("..order.domain..", "..order.application..", "..order.web..")
                .because("the engine is reusable for any saga; order specifics live in OrderSagas")
                .check(classes);
    }
}
