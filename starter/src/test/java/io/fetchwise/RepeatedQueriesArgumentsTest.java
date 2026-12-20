package io.fetchwise;

import static io.fetchwise.RepeatedQueries.same;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

class RepeatedQueriesArgumentsTest {

    /** Stands for an entity: asking it is never allowed. */
    private static final class Entity {
        @Override public boolean equals(Object o) { throw new AssertionError("equals"); }
        @Override public int hashCode() { throw new AssertionError("hashCode"); }
        @Override public String toString() { throw new AssertionError("toString"); }
    }

    @Test
    void valuesAreComparedByEquals() {
        assertThat(same(1000L, 1000L)).isTrue();
        assertThat(same(1000L, 1001L)).isFalse();
        assertThat(same(1, 1L)).isFalse();
        assertThat(same(null, null)).isTrue();
        assertThat(same(null, "a")).isFalse();
        assertThat(same(TimeUnit.DAYS, TimeUnit.DAYS)).isTrue();
        assertThat(same(PageRequest.of(1, 5), PageRequest.of(1, 5))).isTrue();
        assertThat(same(PageRequest.of(1, 5), PageRequest.of(2, 5))).isFalse();
        assertThat(same(Sort.by("a"), Sort.by("a"))).isTrue();
    }

    @Test
    void entitiesAreComparedByIdentityEvenInsideCollections() {
        Entity one = new Entity();
        Entity two = new Entity();
        assertThat(same(one, one)).isTrue();
        assertThat(same(one, two)).isFalse();
        assertThat(same(new ArrayList<>(List.of(one)), new ArrayList<>(List.of(one)))).isTrue();
        assertThat(same(new ArrayList<>(List.of(one)), new ArrayList<>(List.of(two)))).isFalse();
        assertThat(same(new Object[] {one, null}, new Object[] {one, null})).isTrue();
        assertThat(same(new Object[] {one, null}, new Object[] {two, null})).isFalse();
    }

    @Test
    void collectionsOfValuesAreComparedByContent() {
        assertThat(same(Arrays.asList(1, null), Arrays.asList(1, null))).isTrue();
        assertThat(same(List.of(1, 2, 3), List.of(1, 2, 4))).isFalse();
        assertThat(same(new LinkedHashSet<>(Set.of(1, 2)), new LinkedHashSet<>(Set.of(2, 1)))).isTrue();
        assertThat(same(new LinkedHashSet<>(Set.of(1, 2)), new LinkedHashSet<>(Set.of(1, 3)))).isFalse();
    }
}
