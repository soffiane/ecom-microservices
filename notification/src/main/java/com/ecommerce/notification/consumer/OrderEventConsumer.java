package com.ecommerce.notification.consumer;

import com.ecommerce.notification.dto.OrderCreatedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Service;

import java.util.function.Consumer;

@Service
@Slf4j
public class OrderEventConsumer {

//    @RabbitListener(queues = "${rabbitmq.queue.name}")
//    public void consumeOrderEvent(OrderCreatedEvent orderEvent) {
//        log.info("Order event consumed {}", orderEvent);
//    }

    @Bean
    public Consumer<OrderCreatedEvent> consumeOrderEvent() {
        return orderEvent -> log.info("Order event consumed {}", orderEvent);
    }
}
