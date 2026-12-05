package org.fuin.porelo.intellij;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The platform's code-review API is experimental and may change with any IDE: one package over it
 * is what is replaced then, which a use anywhere else would make a search through the plugin.
 */
class ReviewAdapterAloneTest {

    private static final String REVIEW = "org.fuin.porelo.intellij.review..";

    /** The experimental code-review API, Kotlin's coroutines and Kotlin's own types. */
    private static final String[] ADAPTED = {
        "com.intellij.collaboration..", "kotlin..", "kotlinx.."
    };

    private static final JavaClasses MAIN =
            new ClassFileImporter()
                    .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                    .importPackages("org.fuin.porelo.intellij");

    @Test
    @DisplayName(
            "Only the review package uses the platform's code-review API or Kotlin's types and coroutines")
    void onlyTheReviewPackageUsesTheAdaptedApi() {
        // A guard that finds no use passes forever: assert that it finds the adapter's, then where.
        assertThat(
                        MAIN
                                .get("org.fuin.porelo.intellij.review.ReviewDiffExtension")
                                .getDirectDependenciesFromSelf()
                                .stream()
                                .map(Dependency::getTargetClass)
                                .map(target -> target.getPackageName()))
                .as("the packages the adapter uses")
                .anyMatch(name -> name.startsWith("com.intellij.collaboration."));

        noClasses()
                .that()
                .resideOutsideOfPackage(REVIEW)
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(ADAPTED)
                .because("only the review package adapts the code-review API")
                .check(MAIN);
    }
}
