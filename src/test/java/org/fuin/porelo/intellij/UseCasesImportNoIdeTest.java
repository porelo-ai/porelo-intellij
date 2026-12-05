package org.fuin.porelo.intellij;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The use cases run without an IDE, so they are tested without one: none of their classes uses a
 * type of IntelliJ but the plain data of {@code com.intellij.diff.util}, which the plain test task
 * loads.
 */
class UseCasesImportNoIdeTest {

    private static final String USECASE = "org.fuin.porelo.intellij.usecase..";

    private static final JavaClasses MAIN =
            new ClassFileImporter()
                    .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                    .importPackages("org.fuin.porelo.intellij");

    @Test
    @DisplayName("No class of the use cases uses a type of IntelliJ but plain diff data")
    void noUseCaseUsesAnIdeType() {
        // A guard that reads no class passes forever: assert that it reads the use cases.
        assertThat(MAIN.that(resideInAPackage(USECASE)).stream().map(JavaClass::getSimpleName))
                .as("the classes read")
                .contains("Decide", "ReadReview");

        noClasses()
                .that()
                .resideInAPackage(USECASE)
                .should()
                .dependOnClassesThat(
                        resideInAPackage("com.intellij..")
                                .and(resideInAPackage("com.intellij.diff.util..").negate()))
                .because("the use cases run without an IDE")
                .check(MAIN);
    }
}
