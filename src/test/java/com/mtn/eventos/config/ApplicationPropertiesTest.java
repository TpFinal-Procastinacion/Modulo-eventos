package com.mtn.eventos.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = ApplicationPropertiesTest.EmptyTestConfig.class)
@TestPropertySource(properties = {
        "RABBITMQ_HOST=dummy-host",
        "RABBITMQ_PORT=5672",
        "RABBITMQ_USER=dummy-user",
        "RABBITMQ_PASS=dummy-pass",
        "FIREBASE_PROJECT_ID=dummy-project",
        "FIREBASE_SERVICE_ACCOUNT_JSON=ZHVtbXk="
})
class ApplicationPropertiesTest {

    @SpringBootConfiguration
    static class EmptyTestConfig {
    }

    @Autowired
    private Environment environment;

    @Test
    void resolvesRabbitMqPropertiesFromEnvironmentVariables() {
        assertThat(environment.getProperty("spring.rabbitmq.host")).isEqualTo("dummy-host");
        assertThat(environment.getProperty("spring.rabbitmq.port")).isEqualTo("5672");
        assertThat(environment.getProperty("spring.rabbitmq.username")).isEqualTo("dummy-user");
        assertThat(environment.getProperty("spring.rabbitmq.password")).isEqualTo("dummy-pass");
        assertThat(environment.getProperty("spring.rabbitmq.publisher-confirm-type")).isEqualTo("correlated");
        assertThat(environment.getProperty("spring.rabbitmq.publisher-returns")).isEqualTo("true");
    }

    @Test
    void resolvesFirebasePropertiesFromEnvironmentVariables() {
        assertThat(environment.getProperty("firebase.project-id")).isEqualTo("dummy-project");
        assertThat(environment.getProperty("firebase.service-account-json")).isEqualTo("ZHVtbXk=");
    }

    @Test
    void loggingLevelForApplicationPackageIsInfo() {
        assertThat(environment.getProperty("logging.level.com.mtn.eventos")).isEqualTo("INFO");
    }
}
