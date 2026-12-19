package io.fetchwise;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootVersion;

/** Guards the point of this module: if a dependency pulled in Boot 4, the other tests would prove nothing. */
class Boot3Test {

    @Test
    void theseTestsRunOnBoot3AndHibernate6() {
        assertThat(SpringBootVersion.getVersion()).startsWith("3.");
        assertThat(org.hibernate.Version.getVersionString()).startsWith("6.");
    }
}
