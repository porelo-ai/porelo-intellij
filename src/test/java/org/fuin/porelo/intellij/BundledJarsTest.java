package org.fuin.porelo.intellij;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Reads the jars the plugin's zip bundles: a third-party jar in it reaches every person who
 * installs the plugin, and must travel with its license text, which only Failsafe does.
 */
class BundledJarsTest {

    private static final String SNAPSHOT = "-SNAPSHOT";
    private static final String DESCRIPTION =
            "the jars in the zip's lib/, each of which ships to whoever installs it";
    private static final String PLUGIN_VERSION = "1.2.0";
    private static final String PLUGIN_JAR = "porelo-intellij-" + PLUGIN_VERSION + ".jar";

    /** Each library the zip ships, with its version's name in the catalog. */
    private static final Map<String, String> LIBRARIES =
            Map.of(
                    "porelo-wire", "porelo-wire",
                    "porelo-contracts-base", "porelo-contracts",
                    "porelo-contracts-http", "porelo-contracts",
                    "porelo-contracts-daemon", "porelo-contracts",
                    "porelo-connections", "porelo-connections",
                    "failsafe", "failsafe");

    /** The SHA-256 of LICENSE in Failsafe's source at the version bundled. */
    private static final String FAILSAFE_LICENSE =
            "0cec06e0e55fbc3dc5cee4fca9b607f66cb8f4e4dbcf3b3c013594dd156732e9";

    @Test
    @DisplayName(
            "the plugin's zip bundles the plugin's own jar and each library it runs on, and no other"
                    + " jar")
    void theZipBundlesOnlyTheLibrariesNamed() throws IOException {
        final Map<String, String> versions = new HashMap<>();
        for (final Map.Entry<String, String> library : LIBRARIES.entrySet()) {
            versions.put(library.getKey(), catalogVersion(library.getValue()));
        }

        assertBundlesOnly(
                jarsIn(Path.of(System.getProperty("porelo.zip"))),
                System.getProperty("porelo.version"),
                versions);
    }

    @Test
    @DisplayName("Failsafe's license text ships beside its jar, as its source holds it")
    void failsafesLicenseShipsBesideIt() throws Exception {
        final String name =
                "porelo-intellij/lib/failsafe-" + catalogVersion("failsafe") + "-LICENSE.txt";
        try (ZipFile zip = new ZipFile(System.getProperty("porelo.zip"))) {
            final ZipEntry text = zip.getEntry(name);
            assertThat(text).as("%s in the zip", name).isNotNull();
            assertThat(
                            java.util.HexFormat.of()
                                    .formatHex(
                                            java.security.MessageDigest.getInstance("SHA-256")
                                                    .digest(
                                                            zip.getInputStream(text)
                                                                    .readAllBytes())))
                    .as("the text's SHA-256")
                    .isEqualTo(FAILSAFE_LICENSE);
        }
    }

    @ParameterizedTest(name = "{0} for {1}")
    @CsvSource({
        "0.5.1-SNAPSHOT, 0.5.1-SNAPSHOT",
        "0.5.1-20261205.162322-1, 0.5.1-SNAPSHOT",
        "0.5.1, 0.5.1"
    })
    @DisplayName(
            "a library passes as Gradle caches a snapshot, as a repository names it, and as a"
                    + " release")
    void aLibraryPassesUnderItsNames(String named, String version) {
        assertBundlesOnly(jars(named), PLUGIN_VERSION, all(version));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedJars")
    @DisplayName(
            "any jar but the plugin's own and one of each library, of the catalog's versions, is"
                    + " refused")
    void otherJarsAreRefused(String what, List<String> jars, String version) {
        assertThatThrownBy(() -> assertBundlesOnly(jars, PLUGIN_VERSION, all(version)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(DESCRIPTION);
    }

    static Stream<Arguments> refusedJars() {
        final String snapshot = "0.5.1-SNAPSHOT";
        final Stream.Builder<Arguments> refused = Stream.builder();
        refused.add(
                Arguments.of(
                        "a third-party jar beside them",
                        with(jars(snapshot), "commons-lang3-3.17.0.jar"),
                        snapshot));
        refused.add(
                Arguments.of(
                        "the varlink client beside them",
                        with(jars(snapshot), "porelo-wire-varlink-0.5.1-SNAPSHOT.jar"),
                        snapshot));
        refused.add(
                Arguments.of(
                        "another plugin version",
                        without(jars(snapshot), PLUGIN_JAR, "porelo-intellij-1.2.1.jar"),
                        snapshot));
        for (final String library : LIBRARIES.keySet()) {
            final String jar = library + "-" + snapshot + ".jar";
            refused.add(
                    Arguments.of("no " + library, without(jars(snapshot), jar, null), snapshot));
            refused.add(
                    Arguments.of(
                            "two " + library + " jars",
                            with(jars(snapshot), library + "-0.5.1-20261205.162322-1.jar"),
                            snapshot));
            for (final String wrong : List.of("0.5.2-20261205.162322-1", "0.5.1-2026")) {
                refused.add(
                        Arguments.of(
                                library + " as " + wrong,
                                without(jars(snapshot), jar, library + "-" + wrong + ".jar"),
                                snapshot));
            }
            for (final String wrong : List.of("0.5.1-20261205.162322-1", snapshot)) {
                refused.add(
                        Arguments.of(
                                library + " as " + wrong + " for a release",
                                without(
                                        jars("0.5.1"),
                                        library + "-0.5.1.jar",
                                        library + "-" + wrong + ".jar"),
                                "0.5.1"));
            }
        }
        return refused.build();
    }

    /** The plugin's jar and each library's, under the version given. */
    private static List<String> jars(String named) {
        final List<String> jars = new ArrayList<>(List.of(PLUGIN_JAR));
        for (final String library : LIBRARIES.keySet()) {
            jars.add(library + "-" + named + ".jar");
        }
        return jars;
    }

    private static List<String> with(List<String> jars, String more) {
        jars.add(more);
        return jars;
    }

    private static List<String> without(List<String> jars, String gone, String instead) {
        assertThat(jars.remove(gone)).as("%s was there to take out", gone).isTrue();
        if (instead != null) {
            jars.add(instead);
        }
        return jars;
    }

    private static Map<String, String> all(String version) {
        final Map<String, String> versions = new HashMap<>();
        LIBRARIES.keySet().forEach(library -> versions.put(library, version));
        return versions;
    }

    /**
     * Passes when the jars are exactly the plugin's own and one of each library in its version. A
     * snapshot reaches the zip under either name: Gradle caches a published one as {@code
     * -SNAPSHOT}, but takes a {@code file://} repository's jar in place, under its timestamped
     * name.
     */
    private static void assertBundlesOnly(
            List<String> jars, String pluginVersion, Map<String, String> versions) {
        final List<Pattern> expected = new ArrayList<>();
        expected.add(poreloJar("porelo-intellij", pluginVersion));
        versions.forEach((library, version) -> expected.add(poreloJar(library, version)));
        assertThat(jars).as(DESCRIPTION).hasSameSizeAs(expected);
        assertThat(expected)
                .as(DESCRIPTION)
                .allSatisfy(
                        one ->
                                assertThat(jars)
                                        .filteredOn(jar -> one.matcher(jar).matches())
                                        .as("jars that are %s", one)
                                        .hasSize(1));
    }

    private static Pattern poreloJar(String artifact, String version) {
        if (version.endsWith(SNAPSHOT)) {
            final String base = version.substring(0, version.length() - SNAPSHOT.length());
            return Pattern.compile(
                    Pattern.quote(artifact + "-" + base)
                            + "-(SNAPSHOT|[0-9]{8}\\.[0-9]{6}-[0-9]+)\\.jar");
        }
        return Pattern.compile(Pattern.quote(artifact + "-" + version + ".jar"));
    }

    private static List<String> jarsIn(Path zip) throws IOException {
        final List<String> jars = new ArrayList<>();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (ZipEntry entry : Collections.list(file.entries())) {
                final String name = entry.getName();
                if (name.endsWith(".jar")) {
                    assertThat(name)
                            .as("a jar of the zip, which the IDE loads from the plugin's lib/")
                            .startsWith("porelo-intellij/lib/");
                    jars.add(name.substring("porelo-intellij/lib/".length()));
                }
            }
        }
        return jars;
    }

    private static String catalogVersion(String name) throws IOException {
        final Matcher version =
                Pattern.compile("(?m)^" + Pattern.quote(name) + " = \"([^\"]+)\"$")
                        .matcher(Files.readString(Path.of("gradle/libs.versions.toml")));
        assertThat(version.find())
                .as("gradle/libs.versions.toml names a version for " + name)
                .isTrue();
        return version.group(1);
    }
}
