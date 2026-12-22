package org.fuin.porelo.intellij;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.planted.Unlisted;
import org.junit.jupiter.api.Test;

/**
 * Holds the plugin to the Porelo packages of the modules its build declares directly. Harm: a class
 * that reaches a Porelo module only through another dependency, or one the plugin may not use.
 */
class PackageRelationsTest {

    /** The plugin's own packages. */
    private static final String OWN = "org.fuin.porelo.intellij..";

    /** Each Porelo artifact the build declares outside test scope, with its packages. */
    private static final Map<String, String> ALLOWED =
            Map.of(
                    "porelo-wire", "org.fuin.porelo.wire",
                    "porelo-contracts-http", "org.fuin.porelo.contracts.http",
                    "porelo-contracts-daemon", "org.fuin.porelo.contracts.daemon..",
                    "porelo-contracts-base", "org.fuin.porelo.contracts.base",
                    "porelo-connections", "org.fuin.porelo.connections..");

    /**
     * Main code alone: the platform's Gradle plugin instruments the test classes into a folder that
     * ArchUnit's own option takes for main code.
     */
    private static final ImportOption MAIN_CODE =
            location ->
                    ImportOption.Predefined.DO_NOT_INCLUDE_TESTS.includes(location)
                            && !location.contains("/instrumentTestCode/");

    @Test
    void usesOnlyThePackagesOfWhatItsBuildDeclares() {
        rule().check(imported());
    }

    @Test
    void theListIsTheBuildsDirectPoreloDependencies() {
        assertThat(declared())
                .as("the Porelo artifacts build.gradle.kts declares outside test scope")
                .isEqualTo(new TreeSet<>(ALLOWED.keySet()));
    }

    @Test
    void theImportHoldsThisModuleAndEveryListedPackage() {
        final JavaClasses classes = imported();
        Stream.concat(Stream.of(OWN), ALLOWED.values().stream())
                .forEach(
                        pkg ->
                                assertThat(classes.stream().anyMatch(resideInAPackage(pkg)::test))
                                        .as("the import holds classes of %s", pkg)
                                        .isTrue());
    }

    @Test
    void aClassThatReachesAnUnlistedPackageBreaksTheRule() {
        assertThatThrownBy(() -> rule().check(imported(PlantedReach.class, Unlisted.class)))
                .as("the rule with a planted class that uses a package no module lists")
                .hasMessageContaining(PlantedReach.class.getName());
    }

    private static ArchRule rule() {
        final List<String> allowed = new ArrayList<>(ALLOWED.values());
        allowed.add(OWN);
        return noClasses()
                .that()
                .resideInAPackage(OWN)
                .should()
                .dependOnClassesThat(
                        resideInAPackage("org.fuin.porelo..")
                                .and(not(resideInAnyPackage(allowed.toArray(String[]::new)))))
                .because(
                        "a module uses only the Porelo packages of the modules its build declares");
    }

    /** The main classes, and the planted test classes named. */
    private static JavaClasses imported(final Class<?>... planted) {
        final List<String> files =
                Stream.of(planted)
                        .map(type -> type.getName().replace('.', '/') + ".class")
                        .toList();
        return new ClassFileImporter()
                .withImportOption(
                        location ->
                                MAIN_CODE.includes(location)
                                        || files.stream().anyMatch(location::contains))
                .importPackages("org.fuin.porelo");
    }

    /**
     * The Porelo artifacts build.gradle.kts declares outside test scope, as the test task passes
     * them.
     */
    static Set<String> declared() {
        final String modules =
                Objects.requireNonNull(
                        System.getProperty("porelo.modules"),
                        "the build passes its Porelo modules as porelo.modules");
        return Arrays.stream(modules.split(","))
                .filter(module -> !module.isBlank())
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
