package com.mtn.eventos.config;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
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
        void exactlySevenDurableQueuesWithContractNames() {
            assertThat(queues).hasSize(7);

            Map<String, Boolean> durableByName = queues.stream()
                    .collect(Collectors.toMap(Queue::getName, Queue::isDurable));

            assertThat(durableByName).containsExactlyInAnyOrderEntriesOf(Map.of(
                    "ranking_changed", true,
                    "challenge_ended", true,
                    "streak_broken", true,
                    "challenge_started", true,
                    "member_joined", true,
                    "streak_milestone", true,
                    "streak_at_risk", true));
        }

        @Autowired
        private List<Declarables> declarables;

        @Autowired
        private TopicExchange eventsExchange;

        @Test
        void sharedExchangeKeepsOneExactBindingPerNotificationQueue() {
            assertThat(eventsExchange.getName()).isEqualTo("eventos");
            assertThat(eventsExchange.isDurable()).isTrue();
            assertThat(eventsExchange.isAutoDelete()).isFalse();

            List<Binding> bindings = declarables.stream()
                    .flatMap(d -> d.getDeclarablesByType(Binding.class).stream())
                    .toList();
            assertThat(bindings).extracting(Binding::getDestination)
                    .containsExactlyInAnyOrderElementsOf(RabbitMqConfig.EVENT_QUEUES);
            assertThat(bindings).allSatisfy(binding -> {
                assertThat(binding.getExchange()).isEqualTo(eventsExchange.getName());
                assertThat(binding.getRoutingKey()).isEqualTo(binding.getDestination());
                assertThat(binding.isDestinationQueue()).isTrue();
            });
        }

        @Test
        void everyQueueDeadLettersToItsOwnDlq() {
            for (Queue queue : queues) {
                assertThat(queue.getArguments())
                        .containsEntry("x-dead-letter-exchange", "")
                        .containsEntry("x-dead-letter-routing-key", queue.getName() + ".dlq");
            }
        }

        @Test
        void declaresOneDurableDlqPerQueue() {
            List<String> dlqs = declarables.stream()
                    .flatMap(d -> d.getDeclarablesByType(Queue.class).stream())
                    .filter(Queue::isDurable)
                    .map(Queue::getName)
                    .toList();
            assertThat(dlqs).containsExactlyInAnyOrderElementsOf(
                    RabbitMqConfig.EVENT_QUEUES.stream().map(n -> n + ".dlq").toList());
        }

        @Test
        void rabbitTemplateUsesJackson2JsonMessageConverter() {
            assertThat(rabbitTemplate.getMessageConverter()).isInstanceOf(Jackson2JsonMessageConverter.class);
        }
    }
}
