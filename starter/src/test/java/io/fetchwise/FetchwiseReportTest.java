package io.fetchwise;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.FetchwiseReport.Key;
import org.junit.jupiter.api.Test;

class FetchwiseReportTest {

    private final FetchwiseReport report = new FetchwiseReport();

    private static Key key(String path) {
        return new Key("OwnerRepository.findAll", "OwnerController.list", "GET /owners?", "Owner", path, 1, false, false);
    }

    @Test
    void endpointsReadLikeEndpoints() {
        assertThat(FetchwiseReport.readable("GET /owners?")).isEqualTo("GET /owners");
        assertThat(FetchwiseReport.readable("GET /owners?lastName,page")).isEqualTo("GET /owners?lastName,page");
        assertThat(FetchwiseReport.readable("GET ??")).isEqualTo("none");
        assertThat(FetchwiseReport.readable("GET ??page")).isEqualTo("none");
        assertThat(FetchwiseReport.readable("none")).isEqualTo("none");
    }

    @Test
    void callersReadLikeMethods() {
        assertThat(FetchwiseReport.withoutLambda("Fixture$Loops.lambda$oneByOne$0:12")).isEqualTo("Fixture$Loops.oneByOne:12");
        assertThat(FetchwiseReport.withoutLambda("Fixture$Library.load")).isEqualTo("Fixture$Library.load");
    }

    @Test
    void aFindingIsAnnouncedOnceOnTheCallThatReachesTheThreshold() {
        assertThat(report.add(key("pets"), true, 10, 2)).isNull();
        assertThat(report.add(key("pets"), false, 0, 2)).isNull();
        assertThat(report.add(key("pets"), true, 10, 2)).isNotNull();
        assertThat(report.add(key("pets"), true, 10, 2)).isNull();
    }

    @Test
    void oneQueryPerCallIsNotAnNPlusOne() {
        for (int i = 0; i < 5; i++) {
            assertThat(report.add(key("pets"), true, 1, 3)).isNull();
        }
        assertThat(report.findings()).isEmpty();
    }

    @Test
    void hibernateLimitsJoinedListsInSqlSince74() {
        for (String version : new String[] {"7.4.0.Final", "7.4.13.Final", "7.10.1.Final", "8.0.0.Beta1"}) {
            assertThat(FetchwiseReport.limitsJoinedListsInSql(version)).as(version).isTrue();
        }
        for (String version : new String[] {"6.6.40.Final", "7.0.0.Final", "7.3.9.Final", "[WORKING]", ""}) {
            assertThat(FetchwiseReport.limitsJoinedListsInSql(version)).as(version).isFalse();
        }
    }

    @Test
    void theTableStopsGrowing() {
        for (int i = 0; i < FetchwiseReport.MAX_KEYS + 10; i++) {
            report.add(key("p" + i), true, 5, 0);
        }
        assertThat(report.findings()).hasSize(FetchwiseReport.MAX_KEYS);
    }
}
