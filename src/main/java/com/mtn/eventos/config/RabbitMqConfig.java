package com.mtn.eventos.config;

import org.springframework.amqp.core.Queue;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMqConfig {

    public static final String RANKING_CHANGED_QUEUE = "ranking_changed";
    public static final String CHALLENGE_ENDED_QUEUE = "challenge_ended";
    public static final String STREAK_BROKEN_QUEUE = "streak_broken";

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
    public Queue rankingChangedQueue() {
        return new Queue(RANKING_CHANGED_QUEUE, true);
    }

    @Bean
    public Queue challengeEndedQueue() {
        return new Queue(CHALLENGE_ENDED_QUEUE, true);
    }

    @Bean
    public Queue streakBrokenQueue() {
        return new Queue(STREAK_BROKEN_QUEUE, true);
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
