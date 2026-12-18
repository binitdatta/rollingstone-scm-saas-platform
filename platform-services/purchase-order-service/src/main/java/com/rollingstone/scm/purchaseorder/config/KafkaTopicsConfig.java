package com.rollingstone.scm.purchaseorder.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** The topic this service owns. 6 partitions: records of one tenant/type/id always land on the same one, in order. */
@Configuration
public class KafkaTopicsConfig {

    @Bean
    NewTopic purchaseOrderEventsTopic(ScmPurchaseOrderProperties properties) {
        return TopicBuilder.name(properties.outbox().topic()).partitions(6).replicas(1).build();
    }
}
