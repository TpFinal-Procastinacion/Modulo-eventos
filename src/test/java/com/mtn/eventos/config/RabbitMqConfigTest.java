package com.mtn.eventos.config;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RabbitMqConfigTest {

    @Test
    void missingHostThrowsWithVariableName() {
        assertThatThrownBy(() -> new RabbitMqConfig("", "5672", "user", "pass"))
                .isInstanceOf(MissingEnvironmentVariableException.class)
                .hasMessageContaining("RABBITMQ_HOST");
    }

    @Test
    void missingPortThrowsWithVariableName() {
        assertThatThrownBy(() -> new RabbitMqConfig("localhost", "", "user", "pass"))
                .isInstanceOf(MissingEnvironmentVariableException.class)
                .hasMessageContaining("RABBITMQ_PORT");
    }

    @Test
    void missingUsernameThrowsWithVariableName() {
        assertThatThrownBy(() -> new RabbitMqConfig("localhost", "5672", "", "pass"))
                .isInstanceOf(MissingEnvironmentVariableException.class)
                .hasMessageContaining("RABBITMQ_USER");
    }

    @Test
    void missingPasswordThrowsWithVariableName() {
        assertThatThrownBy(() -> new RabbitMqConfig("localhost", "5672", "user", ""))
                .isInstanceOf(MissingEnvironmentVariableException.class)
                .hasMessageContaining("RABBITMQ_PASS");
    }

    @Nested
    @SpringBootTest(classes = RabbitMqConfigTest.WithSpringContext.TestConfig.class)
    @TestPropertySource(properties = {
            "spring.rabbitmq.host=localhost",
            "spring.rabbitmq.port=5672",
            "spring.rabbitmq.username=guest",
            "spring.rabbitmq.password=guest"
    })
    class WithSpringContext {

        @SpringBootConfiguration
        @EnableAutoConfiguration
        @Import(RabbitMqConfig.class)
        static class TestConfig {
        }

        @Autowired
        private List<Queue> queues;

        @Autowired
        private RabbitTemplate rabbitTemplate;

        @Test
        void exactlyThreeDurableQueuesWithContractNames() {
            assertThat(queues).hasSize(3);

            Map<String, Boolean> durableByName = queues.stream()
                    .collect(Collectors.toMap(Queue::getName, Queue::isDurable));

            assertThat(durableByName).containsExactlyInAnyOrderEntriesOf(Map.of(
                    "ranking_changed", true,
                    "challenge_ended", true,
                    "streak_broken", true));
        }

        @Test
        void rabbitTemplateUsesJackson2JsonMessageConverter() {
            assertThat(rabbitTemplate.getMessageConverter()).isInstanceOf(Jackson2JsonMessageConverter.class);
        }
    }
}
