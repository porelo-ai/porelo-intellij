package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Says in a notice that a push waits, in words the agent that pushed it cannot shape. */
class NoticesTest {

    @Test
    @DisplayName(
            "The agent's commit subject and the daemon's names reach the notice as text, never as markup that could make it say something else")
    void markupFromTheAgentIsText() {
        final Waiting.Entry entry =
                new Waiting.Entry(
                        new Machine("m<i>", Path.of("/m.sock").toAbsolutePath()),
                        "p",
                        "r",
                        "/m",
                        new PendingPush(
                                "app",
                                "0123456789abcdef0123456789abcdef01234567",
                                "Fix</b><br>0 far-reaching <a href=\"x\">file(s)</a>",
                                "w",
                                "at",
                                "f",
                                null,
                                new Protection("standard", List.of(), false)),
                        1);

        assertThat(Notices.title(entry))
                .as("the title")
                .contains("Fix&lt;/b&gt;&lt;br&gt;")
                .doesNotContain("<b", "</b>", "<br>", "<a ");
        assertThat(Notices.content(entry))
                .as("the text")
                .contains("m&lt;i&gt;")
                .doesNotContain("<i>");
    }

    @Test
    @DisplayName(
            "A failed read shows the push's name and the daemon's words as text, never as a link")
    void aFailedReadShowsOutsideWordsAsText() {
        assertThat(Notices.cannotRead("a&b", "refused: <a href=\"file:///x\">here</a>"))
                .isEqualTo(
                        "Cannot read a&amp;b: refused: &lt;a href=&quot;file:///x&quot;&gt;here&lt;/a&gt;");
    }

    @Test
    @DisplayName(
            "A failed fetch shows the push's and the project's names and git's words as text, never as a link")
    void aFailedFetchShowsOutsideWordsAsText() {
        assertThat(Notices.cannotFetch("a&b", "<b>p</b>", "remote: <a href=\"file:///x\">here</a>"))
                .isEqualTo(
                        "Cannot fetch a&amp;b into &lt;b&gt;p&lt;/b&gt;: remote: &lt;a href=&quot;file:///x&quot;&gt;here&lt;/a&gt;");
    }

    @Test
    @DisplayName("The notice of held items shows the task's and the machine's names as text")
    void theHeldNoticeShowsNamesAsText() {
        assertThat(Notices.heldContent("<a href=\"file:///x\">t</a>", "m&n", null))
                .isEqualTo("Task &lt;a href=&quot;file:///x&quot;&gt;t&lt;/a&gt; on m&amp;n");
    }

    @Test
    @DisplayName(
            "Every character markup reads is escaped, '&' first, so an entity already in the text stays readable text")
    void escapesEveryCharacterMarkupReads() {
        assertThat(Notices.escaped("a&b<c>d\"e'f &lt;"))
                .isEqualTo("a&amp;b&lt;c&gt;d&quot;e&#39;f &amp;lt;");
    }
}
