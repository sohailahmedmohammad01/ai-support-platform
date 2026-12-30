package dev.supportplatform.audit;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.stereotype.Component;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class RefundEventListener {

    static final String TOPIC = "refund-events";
    static final String BROKEN = "refund-events-broken";

    private final AuditStore store;
    private final JsonMapper json;

    RefundEventListener(AuditStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    /** Kafka moves on only after this returns, so an event is not lost if the service stops halfway. */
    @KafkaListener(topics = TOPIC)
    void receive(String message) {
        store.add(json.readValue(message, RefundEvent.class));
    }

    @Configuration
    static class Setup {

        @Bean
        NewTopic events() {
            return TopicBuilder.name(TOPIC).partitions(3).replicas(1).build();
        }

        @Bean
        NewTopic broken() {
            return TopicBuilder.name(BROKEN).partitions(1).replicas(1).build();
        }

        /** A broken event is set aside, so it can't block the ones behind it. */
        @Bean
        DefaultErrorHandler errors(KafkaTemplate<Object, Object> kafka) {
            DefaultErrorHandler handler = new DefaultErrorHandler(
                    new DeadLetterPublishingRecoverer(kafka, (event, problem) -> new TopicPartition(BROKEN, 0)),
                    new FixedBackOff(500, 2));
            handler.addNotRetryableExceptions(JacksonException.class, IllegalArgumentException.class);
            // The event is fine when only the database is away. Then keep trying, and never set it aside.
            handler.setBackOffFunction((event, problem) -> databaseIsAway(problem) ? patient() : null);
            return handler;
        }

        private static ExponentialBackOff patient() {
            ExponentialBackOff backOff = new ExponentialBackOff(500, 2);
            backOff.setMaxInterval(10_000);
            return backOff;
        }

        private static boolean databaseIsAway(Throwable problem) {
            for (Throwable t = problem; t != null; t = t.getCause()) {
                if (t instanceof CannotCreateTransactionException || t instanceof TransientDataAccessException
                        || t instanceof DataAccessResourceFailureException) {
                    return true;
                }
            }
            return false;
        }
    }
}
