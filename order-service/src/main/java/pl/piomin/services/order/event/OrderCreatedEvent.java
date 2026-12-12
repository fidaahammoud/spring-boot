package pl.piomin.services.order.event;

import java.time.Instant;

/**
 * Event published on RabbitMQ (exchange "orders", routing key "order.created") for every
 * product line of a newly created order. Schema: see docs/broker.md §4.
 *
 * @param eventId      unique id of the event (UUID), also the AMQP message-id; the consumer
 *                     stores it under a unique index (idempotence)
 * @param eventType    always "order.created"
 * @param eventVersion version of this schema (incremented on incompatible changes)
 * @param source       service that produced the event
 * @param timestamp    when the order was created (UTC, ISO-8601)
 * @param orderId      id of the order in order-service's database
 * @param customerId   customer who placed the order
 * @param orderStatus  status decided at creation (ACCEPTED or REJECTED)
 * @param productId    ordered product
 * @param quantity     how many times this product appears in the order (>= 1)
 */
public record OrderCreatedEvent(
        String eventId,
        String eventType,
        int eventVersion,
        String source,
        Instant timestamp,
        Long orderId,
        Long customerId,
        String orderStatus,
        Long productId,
        int quantity) {

    public static final String EVENT_TYPE = "order.created";
    public static final int VERSION = 1;
}
