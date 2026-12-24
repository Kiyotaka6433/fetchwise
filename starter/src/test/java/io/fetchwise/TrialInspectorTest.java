package io.fetchwise;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TrialInspectorTest {

    @ParameterizedTest
    @ValueSource(strings = {"select 1", "  SELECT a from t", "/* load Owner */ select o.id from owner o",
            "with x as (select 1) select * from x", "(select 1) union (select 2)", "-- why\nselect 1"})
    void reading(String sql) {
        assertThat(TrialInspector.writes(sql)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"insert into t values (1)", "/* select */ update t set a=1", "DELETE from t", "merge into t",
            "with x as (delete from t returning *) select * from x", "call clean_up()", "{call clean_up()}",
            "truncate table t", "", "refresh materialized view v"})
    void writing(String sql) {
        assertThat(TrialInspector.writes(sql)).isTrue();
    }
}
