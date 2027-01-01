package org.fuin.porelo.intellij.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Says what protection a task lacked. Harm: a person decides on work believing a protection was
 * kept that was not, or reads the runtime's own text as the plugin's.
 */
class ProtectionTest {

    @Test
    @DisplayName("A task the daemon calls not weaker has no words, whatever else it says")
    void aTaskNotWeakerHasNoWords() {
        assertThat(Protection.of("standard", List.of(), false).words()).isNull();
        assertThat(Protection.of("gvisor", List.of("security_label"), false).words()).isNull();
        assertThat(Protection.of(null, null, false).words()).isNull();
    }

    @Test
    @DisplayName("Each missing protection is said by its sentence, under the runtime's name")
    void namesEachMissingProtection() {
        assertThat(Protection.of("standard", List.of("credentials_outside", "gate"), true).words())
                .isEqualTo(
                        "Weaker protection under standard: A real credential may be inside a"
                                + " task's container. A task's work cannot be held at the git gate"
                                + " for a person.");
    }

    @Test
    @DisplayName("What the daemon leaves out counts as weaker and is said as not known")
    void whatIsLeftOutCountsAsWeaker() {
        assertThat(Protection.of(null, null, null))
                .as("a task nothing is said of")
                .isEqualTo(Protection.UNKNOWN);
        assertThat(Protection.UNKNOWN.words())
                .isEqualTo("Its runtime is not known, so no protection is certain.");
        assertThat(Protection.of("standard", null, null).words())
                .as("a runtime without what it lacks")
                .isEqualTo(
                        "Weaker protection under standard: it did not say what is missing, so no"
                                + " protection is certain.")
                .isEqualTo(Protection.of("standard", List.of(), true).words());
    }

    @Test
    @DisplayName("A word the plugin does not know is shown as given, on one line and bounded")
    void showsAnUnknownWordOnOneBoundedLine() {
        assertThat(Protection.of("later", List.of("moat"), true).words())
                .isEqualTo("Weaker protection under later: moat");
        assertThat(Protection.of("a\nb\u202ec", List.of(" "), true).words())
                .as("a line break, a mark that turns the text around and a blank word")
                .isEqualTo(
                        "Weaker protection under a\\nb\\u{202e}c: a protection the machine did not"
                                + " name");
        assertThat(Protection.of("x".repeat(63) + "\u202e", List.of("moat"), true).words())
                .as("a word too long by a character written out")
                .isEqualTo("Weaker protection under " + "x".repeat(63) + " … cut: moat");
    }

    @Test
    @DisplayName("Every protection the contract names has a sentence, and no other word has one")
    void everyProtectionOfTheContractHasASentence() throws Exception {
        final Set<String> words = new TreeSet<>();
        for (final Field field :
                org.fuin.porelo.contracts.daemon.taskcontrol.Protection.class.getFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == String.class) {
                words.add((String) field.get(null));
            }
        }

        assertThat(words).as("the contract's words").contains("credentials_outside", "gate");
        assertThat(new TreeSet<>(Protection.SENTENCES.keySet())).isEqualTo(words);
    }
}
