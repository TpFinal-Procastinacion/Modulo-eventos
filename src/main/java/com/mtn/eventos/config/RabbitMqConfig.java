package com.mtn.eventos.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Configuration
public class RabbitMqConfig {

    public static final String EVENTS_EXCHANGE = "eventos";
    public static final String RANKING_CHANGED_QUEUE = "ranking_changed";
    public static final String CHALLENGE_ENDED_QUEUE = "challenge_ended";
    public static final String STREAK_BROKEN_QUEUE = "streak_broken";
    public static final String CHALLENGE_STARTED_QUEUE = "challenge_started";
    public static final String MEMBER_JOINED_QUEUE = "member_joined";
    public static final String STREAK_MILESTONE_QUEUE = "streak_milestone";
    public static final String STREAK_AT_RISK_QUEUE = "streak_at_risk";

    /** Sufijo de la cola de fallidos de cada cola: streak_broken → streak_broken.dlq. */
    public static final String DLQ_SUFFIX = ".dlq";

    public static final List<String> EVENT_QUEUES = List.of(
            RANKING_CHANGED_QUEUE, CHALLENGE_ENDED_QUEUE, STREAK_BROKEN_QUEUE,
            CHALLENGE_STARTED_QUEUE, MEMBER_JOINED_QUEUE, STREAK_MILESTONE_QUEUE, STREAK_AT_RISK_QUEUE);

    public RabbitMqConfig(
            @Value("${spring.rabbitmq.host:}") String host,
            @Value("${spring.rabbitmq.port:}") String port,
            @Value("${spring.rabbitmq.username:}") String username,
            @Value("${spring.rabbitmq.password:}") String password) {
        requireNonBlank(host, "RABBITMQ_HOST");
        requireNonBlank(port, "RABBITMQ_PORT");
        requireNonBlank(username, "RABBITMQ_USER");
        requireNonBlank(password, "RABBITMQ_PASS");
    }

    @Bean
    public TopicExchange eventsExchange() {
        return new TopicExchange(EVENTS_EXCHANGE, true, false);
    }

    @Bean
    public Declarables eventQueueBindings(TopicExchange eventsExchange) {
        // Notificaciones conserva sus colas, mientras Reportes recibe su propia copia.
        return new Declarables(EVENT_QUEUES.stream()
                .map(queue -> new Binding(queue, Binding.DestinationType.QUEUE,
                        eventsExchange.getName(), queue, null))
                .toList());
    }

    @Bean
    public Queue rankingChangedQueue() {
        return withDeadLetter(RANKING_CHANGED_QUEUE);
    }

    @Bean
    public Queue challengeEndedQueue() {
        return withDeadLetter(CHALLENGE_ENDED_QUEUE);
    }

    @Bean
    public Queue streakBrokenQueue() {
        return withDeadLetter(STREAK_BROKEN_QUEUE);
    }

    @Bean
    public Queue challengeStartedQueue() {
        return withDeadLetter(CHALLENGE_STARTED_QUEUE);
    }

    @Bean
    public Queue memberJoinedQueue() {
        return withDeadLetter(MEMBER_JOINED_QUEUE);
    }

    @Bean
    public Queue streakMilestoneQueue() {
        return withDeadLetter(STREAK_MILESTONE_QUEUE);
    }

    @Bean
    public Queue streakAtRiskQueue() {
        return withDeadLetter(STREAK_AT_RISK_QUEUE);
    }

    /**
     * Cola durable cuyos mensajes rechazados por el consumidor RabbitMQ mueve solo a {@code <nombre>.dlq}.
     * Debe declararse igual que en el Módulo de notificaciones: si los argumentos difieren, RabbitMQ
     * rechaza la declaración (PRECONDITION_FAILED).
     */
    static Queue withDeadLetter(String name) {
        return QueueBuilder.durable(name)
                .deadLetterExchange("")
                .deadLetterRoutingKey(name + DLQ_SUFFIX)
                .build();
    }

    @Bean
    public Declarables deadLetterQueues() {
        return new Declarables(EVENT_QUEUES.stream()
                .map(name -> QueueBuilder.durable(name + DLQ_SUFFIX).build())
                .toList());
    }

    @Bean
    public Jackson2JsonMessageConverter jackson2JsonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    private static void requireNonBlank(String value, String environmentVariableName) {
        if (value == null || value.isBlank()) {
            throw new MissingEnvironmentVariableException(environmentVariableName);
        }
    }
}
