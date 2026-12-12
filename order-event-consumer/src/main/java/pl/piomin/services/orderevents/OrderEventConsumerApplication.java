package pl.piomin.services.orderevents;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * order-event-consumer: listens to the RabbitMQ queue "order.created" and stores every event
 * in the MongoDB collection "order_events" (see docs/broker.md).
 */
@SpringBootApplication
public class OrderEventConsumerApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderEventConsumerApplication.class, args);
    }

}
