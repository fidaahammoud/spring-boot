package pl.piomin.services.orderevents;

import java.time.Instant;

/**
 * Message published by order-service on the "orders" exchange (routing key "order.created").
 * Consumer-side copy of the contract documented in docs/broker.md §4: the two services share no code.
 * Unknown JSON properties are ignored, so the producer may add fields without breaking this service.
 */
public record OrderCreatedEvent(
        String eventId,
        String eventType,
        Integer eventVersion,
        String source,
        Instant timestamp,
        Long orderId,
        Long customerId,
        String orderStatus,
        Long productId,
        Integer quantity) {

    public static final String EVENT_TYPE = "order.created";

    /** @throws InvalidEventException if a mandatory field is missing or wrong */
    public void validate() {
        if (eventId == null || eventId.isBlank()) throw new InvalidEventException("eventId is missing");
        if (!EVENT_TYPE.equals(eventType)) throw new InvalidEventException("unexpected eventType: " + eventType);
        if (orderId == null) throw new InvalidEventException("orderId is missing");
        if (productId == null) throw new InvalidEventException("productId is missing");
        if (quantity == null || quantity < 1) throw new InvalidEventException("quantity must be >= 1");
        if (timestamp == null) throw new InvalidEventException("timestamp is missing");
    }
}
