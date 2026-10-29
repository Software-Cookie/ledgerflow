package com.ledgerflow.inventory;

import com.ledgerflow.testsupport.ArchitectureRules;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class ArchitectureTest {

    @Test
    void followsLedgerFlowArchitectureRules() {
        ArchitectureRules.checkAll(new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.ledgerflow.inventory"), "com.ledgerflow.inventory");
    }
}
