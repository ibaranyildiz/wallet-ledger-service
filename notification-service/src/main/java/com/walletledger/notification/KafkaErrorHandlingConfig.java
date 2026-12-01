package com.walletledger.notification;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.core.JacksonException;

// What happens when handling a message fails.
//
// Spring's default tries a message 10 times in a row and then skips it. That is wrong for us:
// if our database is down for a minute, ten quick attempts fail and the notification is lost.
// So we split the failures into two kinds:
// - A message we cannot understand (not valid JSON, or required fields missing): trying again
//   will never help, so it is logged as an error and skipped at once ("poison message").
// - Anything else (for example the database is down): wait one second and try again, without a limit.
//   The other messages of that partition wait behind it, so nothing is skipped and the order stays.
@Configuration
public class KafkaErrorHandlingConfig {

    // Spring Boot finds this bean and uses it for every @KafkaListener.
    @Bean
    public DefaultErrorHandler kafkaErrorHandler() {
        DefaultErrorHandler errorHandler = new DefaultErrorHandler(
                new FixedBackOff(1000, FixedBackOff.UNLIMITED_ATTEMPTS));
        errorHandler.addNotRetryableExceptions(JacksonException.class, IllegalArgumentException.class);
        return errorHandler;
    }
}
