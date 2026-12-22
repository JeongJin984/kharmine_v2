package com.kharmine.core.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class SeedRunnerTest {

    private static DevSeeder recording(String name, List<String> calls) {
        return new DevSeeder() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public void seed() {
                calls.add(name);
            }
        };
    }

    @Test
    void runsEachSeederOnceInGivenOrder() {
        List<String> calls = new ArrayList<>();
        new SeedRunner("local", List.of(recording("users", calls), recording("ledger", calls))).run(null);
        assertThat(calls).containsExactly("users", "ledger");
    }

    @Test
    void doesNothingWhenNoSeedDataIsDefined() {
        new SeedRunner("test", List.of()).run(null);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "prod", "production", "staging", "LOCAL", " local"})
    void refusesAnyEnvironmentThatIsNotLocalOrTest(String appEnv) {
        List<String> calls = new ArrayList<>();
        assertThatThrownBy(() -> new SeedRunner(appEnv, List.of(recording("users", calls))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(calls).isEmpty();
    }
}
