package com.eirp.operations;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class ArchitectureTest {

    private static final String ROOT = "com.eirp.operations";
    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(ROOT);

    @Test
    void domainDependsOnlyOnJava() {
        noClasses().that().resideInAPackage(ROOT + "..domain..")
                .should().dependOnClassesThat().resideOutsideOfPackages(ROOT + "..domain..", "java..")
                .check(CLASSES);
    }

    @Test
    void applicationDoesNotKnowItsAdapters() {
        noClasses().that().resideInAPackage(ROOT + "..application..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        ROOT + "..adapter..", "org.springframework.jdbc..", "org.springframework.amqp..",
                        "org.springframework.web..", "java.sql..", "software.amazon..", "com.rabbitmq..",
                        "io.micrometer..", "io.opentelemetry..")
                .check(CLASSES);
    }

    /** Los incidentes usan el catálogo y los fallos. Al revés no: cada uno debe poder separarse. */
    @Test
    void modulesDependInOneDirection() {
        noClasses().that().resideInAPackage(ROOT + ".catalog..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        ROOT + ".incident..", ROOT + ".application..", ROOT + ".domain..")
                .check(CLASSES);
        noClasses().that().resideInAnyPackage(ROOT + ".application..", ROOT + ".domain..")
                .should().dependOnClassesThat().resideInAnyPackage(ROOT + ".incident..", ROOT + ".catalog..")
                .check(CLASSES);
    }
}
