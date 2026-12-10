
package com.epam.gym_workload.messaging;

import org.apache.activemq.ActiveMQConnectionFactory;
import org.springframework.jms.core.JmsTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Path;

final class ClassicBroker {

    static final String PASSWORD = "local-test-fixture";

    private ClassicBroker() {
    }

    static GenericContainer<?> container() {
        return new GenericContainer<>("apache/activemq-classic:6.2.0")
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("../gym-crm/docker/activemq/activemq.xml").toAbsolutePath()),
                        "/opt/apache-activemq/conf/activemq.xml")
                .withEnv("ACTIVEMQ_CRM_PASSWORD", PASSWORD)
                .withEnv("ACTIVEMQ_WORKLOAD_PASSWORD", PASSWORD)
                .withEnv("ACTIVEMQ_REPORTS_PASSWORD", PASSWORD)
                .withEnv("ACTIVEMQ_OPERATOR_PASSWORD", PASSWORD)
                .withExposedPorts(61616);
    }

    static String url(GenericContainer<?> broker) {
        return "tcp://%s:%d?connectionTimeout=1000&jms.connectResponseTimeout=1000&jms.sendTimeout=1000"
                .formatted(broker.getHost(), broker.getMappedPort(61616))
                + "&jms.redeliveryPolicy.maximumRedeliveries=3&jms.redeliveryPolicy.initialRedeliveryDelay=300"
                + "&jms.redeliveryPolicy.redeliveryDelay=300&jms.prefetchPolicy.queuePrefetch=1";
    }

    static JmsTemplate operator(GenericContainer<?> broker) {
        var template = new JmsTemplate(new ActiveMQConnectionFactory("operator", PASSWORD, url(broker)));
        template.setReceiveTimeout(5000);
        return template;
    }
}
