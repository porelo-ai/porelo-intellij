package org.fuin.porelo.intellij;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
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
 * installs the plugin without the license and notice texts it must travel with, since the zip
 * carries none.
 */
class BundledJarsTest {

    private static final String SNAPSHOT = "-SNAPSHOT";
    private static final String DESCRIPTION =
            "the jars in the zip's lib/, each of which ships to whoever installs it";
    private static final String PLUGIN_VERSION = "1.2.0";
    private static final String PLUGIN_JAR = "porelo-intellij-" + PLUGIN_VERSION + ".jar";
    private static final String WIRE_SNAPSHOT = "0.5.1-SNAPSHOT";
    private static final String TIMESTAMPED_WIRE = "porelo-wire-0.5.1-20261205.162322-1.jar";

    @Test
    @DisplayName(
            "the plugin's zip bundles the plugin's own jar and porelo-wire, and no third-party jar")
    void theZipBundlesOnlyPorelosOwnJars() throws IOException {
        final String version = System.getProperty("porelo.version");
        final Path zip = Path.of(System.getProperty("porelo.zip"));

        assertBundlesOnly(jarsIn(zip), version, catalogVersion("porelo-wire"));
    }

    @ParameterizedTest(name = "{0} with porelo-wire {1}")
    @CsvSource({
        "porelo-wire-0.5.1-SNAPSHOT.jar, 0.5.1-SNAPSHOT",
        "porelo-wire-0.5.1-20261205.162322-1.jar, 0.5.1-SNAPSHOT",
        "porelo-wire-0.5.1.jar, 0.5.1"
    })
    @DisplayName(
            "porelo-wire passes as Gradle caches a snapshot, as a repository names it, and as a"
                    + " release")
    void poreloWirePassesUnderItsNames(String wire, String wireVersion) {
        assertBundlesOnly(List.of(PLUGIN_JAR, wire), PLUGIN_VERSION, wireVersion);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedJars")
    @DisplayName(
            "any jar but the plugin's own and one porelo-wire of the catalog's version is refused")
    void otherJarsAreRefused(String what, List<String> jars, String wireVersion) {
        assertThatThrownBy(() -> assertBundlesOnly(jars, PLUGIN_VERSION, wireVersion))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(DESCRIPTION);
    }

    static Stream<Arguments> refusedJars() {
        return Stream.of(
                Arguments.of(
                        "a third-party jar beside both",
                        List.of(PLUGIN_JAR, TIMESTAMPED_WIRE, "commons-lang3-3.17.0.jar"),
                        WIRE_SNAPSHOT),
                Arguments.of(
                        "two porelo-wire jars",
                        List.of(PLUGIN_JAR, TIMESTAMPED_WIRE, "porelo-wire-0.5.1-SNAPSHOT.jar"),
                        WIRE_SNAPSHOT),
                Arguments.of("no porelo-wire", List.of(PLUGIN_JAR), WIRE_SNAPSHOT),
                Arguments.of(
                        "another plugin version",
                        List.of("porelo-intellij-1.2.1.jar", TIMESTAMPED_WIRE),
                        WIRE_SNAPSHOT),
                Arguments.of(
                        "porelo-wire of another version",
                        List.of(PLUGIN_JAR, "porelo-wire-0.5.2-20261205.162322-1.jar"),
                        WIRE_SNAPSHOT),
                Arguments.of(
                        "a malformed timestamp",
                        List.of(PLUGIN_JAR, "porelo-wire-0.5.1-2026.jar"),
                        WIRE_SNAPSHOT),
                Arguments.of(
                        "a timestamped jar for a release",
                        List.of(PLUGIN_JAR, TIMESTAMPED_WIRE),
                        "0.5.1"),
                Arguments.of(
                        "a snapshot jar for a release",
                        List.of(PLUGIN_JAR, "porelo-wire-0.5.1-SNAPSHOT.jar"),
                        "0.5.1"));
    }

    /**
     * Passes when the jars are exactly the plugin's own and one porelo-wire of the given version. A
     * snapshot reaches the zip under either name: Gradle caches a published one as {@code
     * -SNAPSHOT}, but takes a {@code file://} repository's jar in place, under its timestamped
     * name.
     */
    private static void assertBundlesOnly(
            List<String> jars, String pluginVersion, String wireVersion) {
        final Pattern wire = wireJar(wireVersion);
        assertThat(jars)
                .as(DESCRIPTION)
                .satisfiesExactlyInAnyOrder(
                        plugin ->
                                assertThat(plugin)
                                        .isEqualTo("porelo-intellij-" + pluginVersion + ".jar"),
                        poreloWire -> assertThat(poreloWire).matches(wire));
    }

    private static Pattern wireJar(String version) {
        if (version.endsWith(SNAPSHOT)) {
            final String base = version.substring(0, version.length() - SNAPSHOT.length());
            return Pattern.compile(
                    Pattern.quote("porelo-wire-" + base)
                            + "-(SNAPSHOT|[0-9]{8}\\.[0-9]{6}-[0-9]+)\\.jar");
        }
        return Pattern.compile(Pattern.quote("porelo-wire-" + version + ".jar"));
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
