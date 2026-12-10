
package com.epam.gym_workload.messaging;

import jakarta.jms.ConnectionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jms.config.DefaultJmsListenerContainerFactory;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "gym.messaging.enabled", havingValue = "true")
class WorkloadJmsConfiguration {

    @Bean
    DefaultJmsListenerContainerFactory jmsListenerContainerFactory(ConnectionFactory connectionFactory,
            @Value("${spring.jms.listener.concurrency:1}") int minimum,
            @Value("${spring.jms.listener.max-concurrency:1}") int maximum) {
        var factory = new DefaultJmsListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setSessionTransacted(true);
        factory.setConcurrency(minimum + "-" + maximum);
        return factory;
    }
}
