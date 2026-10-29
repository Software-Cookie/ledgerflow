package com.ledgerflow.testsupport;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/**
 * Architecture rules every service must obey. Each service has an {@code ArchitectureTest} that calls
 * {@link #checkAll(JavaClasses, String)}, so a violation fails the build, not a code review.
 *
 * <p>Layering inside a service: {@code domain} (pure business rules) &lt;- {@code application} (use cases,
 * transactions) &lt;- {@code web} / {@code messaging} (adapters). Adapters never call each other.</p>
 */
public final class ArchitectureRules {

    /** Money is long minor units. A double anywhere is almost always a money bug waiting to happen. */
    public static final ArchRule NO_FLOATING_POINT_FIELDS = noFields()
            .that().areDeclaredInClassesThat().resideInAPackage("com.ledgerflow..")
            .should().haveRawType(double.class)
            .orShould().haveRawType(float.class)
            .orShould().haveRawType(Double.class)
            .orShould().haveRawType(Float.class)
            .because("money and rates are integers (minor units, basis points, percents); never floating point");

    public static final ArchRule DOMAIN_DOES_NOT_DEPEND_ON_ADAPTERS = noClasses()
            .that().resideInAPackage("..domain..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "..web..", "..messaging..", "..application..",
                    "org.springframework.web..", "org.springframework.kafka..", "jakarta.servlet..")
            .because("the domain holds business rules only and must be testable without web or Kafka");

    public static final ArchRule WEB_DOES_NOT_DEPEND_ON_MESSAGING = noClasses()
            .that().resideInAPackage("..web..")
            .should().dependOnClassesThat().resideInAPackage("..messaging..")
            .because("adapters talk to the application layer, not to each other");

    public static final ArchRule MESSAGING_DOES_NOT_DEPEND_ON_WEB = noClasses()
            .that().resideInAPackage("..messaging..")
            .should().dependOnClassesThat().resideInAPackage("..web..")
            .because("adapters talk to the application layer, not to each other");

    public static final ArchRule CONTROLLERS_LIVE_IN_WEB = classes()
            .that().areAnnotatedWith("org.springframework.web.bind.annotation.RestController")
            .and().resideInAPackage("com.ledgerflow..")
            .and().resideOutsideOfPackages("com.ledgerflow.inbox..", "com.ledgerflow.outbox..")
            .should().resideInAPackage("..web..");

    public static final ArchRule NO_FIELD_INJECTION = noFields()
            .should().beAnnotatedWith("org.springframework.beans.factory.annotation.Autowired")
            .because("constructor injection makes dependencies explicit and classes testable");

    public static void checkAll(JavaClasses classes, String servicePackage) {
        NO_FLOATING_POINT_FIELDS.check(classes);
        DOMAIN_DOES_NOT_DEPEND_ON_ADAPTERS.allowEmptyShould(true).check(classes);
        WEB_DOES_NOT_DEPEND_ON_MESSAGING.allowEmptyShould(true).check(classes);
        MESSAGING_DOES_NOT_DEPEND_ON_WEB.allowEmptyShould(true).check(classes);
        CONTROLLERS_LIVE_IN_WEB.allowEmptyShould(true).check(classes);
        NO_FIELD_INJECTION.allowEmptyShould(true).check(classes);
        slices().matching(servicePackage + ".(*)..").should().beFreeOfCycles().allowEmptyShould(true).check(classes);
    }

    private ArchitectureRules() {
    }
}
