package org.fuin.porelo.intellij.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The names are what an end-to-end test finds the plugin's controls by: two controls under one name
 * would make it act on the wrong one, and a name outside the scheme breaks the list porelo-journeys
 * reads.
 */
class UiNamesTest {

    @Test
    @DisplayName("No two controls share a name")
    void namesAreDistinct() {
        final Map<String, List<UiNames>> byId =
                Arrays.stream(UiNames.values()).collect(Collectors.groupingBy(UiNames::id));

        // A guard over no names passes forever: assert that it reaches them, then what it checks.
        assertThat(byId).as("the names read").containsKey("porelo.held.tree");
        assertThat(byId)
                .as("names given to more than one control")
                .allSatisfy((id, names) -> assertThat(names).as(id).hasSize(1));
    }

    @Test
    @DisplayName(
            "Every name is porelo.<view>.<control> in lower camel case, and every name of a view starts alike")
    void namesFollowTheScheme() {
        assertThat(UiNames.values())
                .extracting(UiNames::id)
                .as("the names")
                .contains("porelo.review.approve")
                .allMatch(id -> id.matches("porelo(\\.[a-z][a-zA-Z0-9]*)+"), "the scheme");

        final Map<UiNames.View, List<String>> views =
                Arrays.stream(UiNames.values())
                        .collect(
                                Collectors.groupingBy(
                                        UiNames::view,
                                        Collectors.mapping(
                                                name -> name.id().split("\\.")[1],
                                                Collectors.toList())));
        assertThat(views.keySet())
                .as("the views that name a control")
                .containsExactlyInAnyOrder(UiNames.View.values());
        assertThat(views)
                .as("each view's second segment")
                .allSatisfy(
                        (view, segments) ->
                                assertThat(segments).as(view.name()).containsOnly(segments.get(0)));
    }
}
