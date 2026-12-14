package io.jobcopilot.resumeassistant.configuration.schema;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.context.ApplicationListener;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Database upgrade settings")
class UpgradeSettingsTest {

    @ParameterizedTest(name = "{0}: {1}={2}")
    @CsvSource({
            "prod,spring.flyway.enabled,false",
            "prod,FLYWAY_BASELINE_ON_MIGRATE,true",
            "dev,FLYWAY_BASELINE_ON_MIGRATE,TRUE",
            "prod,FLYWAY_BASELINE_VERSION,32",
            "prod,spring.flyway.baseline-on-migrate,true",
            "dev,spring.flyway.baseline-version,24",
            "prod,spring.flyway.target,32",
            "prod,spring.flyway.table,other",
            "dev,spring.flyway.schemas,other",
            "prod,spring.flyway.default-schema,other",
            "prod,SPRING_FLYWAY_LOCATIONS,classpath:other"
    })
    @DisplayName("Settings that skip or falsify the upgrade are refused with the key to remove")
    void unsafeSettingsAreRefused(String profile, String key, String value) {
        MockEnvironment environment = environment(profile).withProperty(key, value);

        assertThatThrownBy(() -> UpgradeSettings.require(environment))
                .isInstanceOf(SchemaUpgradeException.class)
                .hasMessageContaining("remove")
                .hasMessageContaining("nothing was changed");
    }

    @ParameterizedTest(name = "{0}: {1}={2}")
    @CsvSource({
            "prod,spring.flyway.enabled,true",
            "prod,FLYWAY_BASELINE_ON_MIGRATE,false",
            "prod,FLYWAY_BASELINE_VERSION,''",
            "dev,spring.flyway.enabled,false"
    })
    @DisplayName("Harmless settings are accepted")
    void harmlessSettingsAreAccepted(String profile, String key, String value) {
        MockEnvironment environment = environment(profile).withProperty(key, value);

        assertThatCode(() -> UpgradeSettings.require(environment)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("A disabled Flyway turns into a read-only check in development")
    void disabledFlywayVerifiesInDevelopment() {
        MockEnvironment environment = environment("dev").withProperty("spring.flyway.enabled", "false");
        ApplicationEnvironmentPreparedEvent event = mock(ApplicationEnvironmentPreparedEvent.class);
        when(event.getEnvironment()).thenReturn(environment);

        new UpgradeSettings().onApplicationEvent(event);

        assertThat(environment.getProperty("spring.flyway.enabled")).isEqualTo("true");
        assertThat(environment.getProperty(UpgradeSettings.VERIFY_ONLY)).isEqualTo("true");
    }

    @Test
    @DisplayName("The application registers the check before any bean is created")
    void checkIsRegistered() {
        assertThat(SpringFactoriesLoader.forDefaultResourceLocation().load(ApplicationListener.class))
                .anyMatch(UpgradeSettings.class::isInstance);
    }

    private static MockEnvironment environment(String profile) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        return environment;
    }
}
