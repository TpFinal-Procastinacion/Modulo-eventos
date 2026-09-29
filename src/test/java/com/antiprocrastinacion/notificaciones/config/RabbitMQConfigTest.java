package com.antiprocrastinacion.notificaciones.config;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RabbitMQConfigTest {

    private final RabbitMQConfig config = new RabbitMQConfig();

    // ── Queues ──────────────────────────────────────────────────────────────

    @Test
    void rankingChangedQueue_isDurableAndNamedCorrectly() {
        Queue queue = config.rankingChangedQueue();
        assertThat(queue.getName()).isEqualTo("ranking_changed");
        assertThat(queue.isDurable()).isTrue();
    }

    @Test
    void challengeEndedQueue_isDurableAndNamedCorrectly() {
        Queue queue = config.challengeEndedQueue();
        assertThat(queue.getName()).isEqualTo("challenge_ended");
        assertThat(queue.isDurable()).isTrue();
    }

    @Test
    void streakBrokenQueue_isDurableAndNamedCorrectly() {
        Queue queue = config.streakBrokenQueue();
        assertThat(queue.getName()).isEqualTo("streak_broken");
        assertThat(queue.isDurable()).isTrue();
    }

    // ── Converter ───────────────────────────────────────────────────────────

    @Test
    void messageConverter_isJackson2JsonMessageConverter() {
        assertThat(config.messageConverter()).isInstanceOf(Jackson2JsonMessageConverter.class);
    }

    // ── Listener container factory ──────────────────────────────────────────

    @Test
    void rabbitListenerContainerFactory_hasManualAcknowledgeMode() {
        SimpleRabbitListenerContainerFactory factory = buildFactory();

        AcknowledgeMode mode = (AcknowledgeMode)
                ReflectionTestUtils.getField(factory, "acknowledgeMode");

        assertThat(mode).isEqualTo(AcknowledgeMode.MANUAL);
    }

    @Test
    void rabbitListenerContainerFactory_hasJackson2JsonConverter() {
        SimpleRabbitListenerContainerFactory factory = buildFactory();

        Object converter = ReflectionTestUtils.getField(factory, "messageConverter");

        assertThat(converter).isInstanceOf(Jackson2JsonMessageConverter.class);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private SimpleRabbitListenerContainerFactory buildFactory() {
        return config.rabbitListenerContainerFactory(
                mock(ConnectionFactory.class),
                config.messageConverter());
    }
}
