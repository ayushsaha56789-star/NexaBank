package com.nexabank.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** Production rules are the default: only a dev or test run is let off them. */
class StartupSecurityCheckTest {

    @Test
    void productionRulesApplyUnlessTheRunIsDevOrTest() {
        assertThat(StartupSecurityCheck.isStrict(env())).as("no profile").isTrue();
        assertThat(StartupSecurityCheck.isStrict(env("staging"))).isTrue();
        assertThat(StartupSecurityCheck.isStrict(env("prod"))).isTrue();
        assertThat(StartupSecurityCheck.isStrict(env("dev", "prod"))).as("prod wins").isTrue();
        assertThat(StartupSecurityCheck.isStrict(env("dev"))).isFalse();
        assertThat(StartupSecurityCheck.isStrict(env("test"))).isFalse();
    }

    private static MockEnvironment env(String... profiles) {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles(profiles);
        return env;
    }
}
