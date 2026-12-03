package com.ecommerce.notification.consumer;

import com.ecommerce.notification.dto.OrderCreatedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Service;

import java.util.Map;

@Service
@Slf4j
public class OrderEventConsumer {

    @RabbitListener(queues = "${rabbitmq.queue.name}")
    public void consumeOrderEvent(OrderCreatedEvent orderEvent) {
        log.info("Order event consumed {}", orderEvent);
    }
}
