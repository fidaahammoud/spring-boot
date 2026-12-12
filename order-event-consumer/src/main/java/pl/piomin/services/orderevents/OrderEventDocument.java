package pl.piomin.services.orderevents;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * One stored order.created event (collection "order_events", database "order_events").
 * Indexes are created at startup (spring.data.mongodb.auto-index-creation): see docs/broker.md §6.
 */
@Document(collection = "order_events")
@CompoundIndex(name = "productId_timestamp", def = "{'productId': 1, 'timestamp': -1}")
public class OrderEventDocument {

    @Id
    private String id;
    /** Unique index: a redelivered or replayed event is never stored twice (idempotence). */
    @Indexed(name = "eventId_unique", unique = true)
    private String eventId;
    private String eventType;
    private Integer eventVersion;
    private String source;
    @Indexed(name = "timestamp_desc", direction = org.springframework.data.mongodb.core.index.IndexDirection.DESCENDING)
    private Instant timestamp;
    @Indexed(name = "orderId")
    private Long orderId;
    private Long customerId;
    private String orderStatus;
    private Long productId;
    private Integer quantity;
    /** When order-event-consumer stored the event. */
    private Instant receivedAt;
    /** AMQP routing key the message was received with. */
    @Field("routingKey")
    private String routingKey;

    public static OrderEventDocument from(OrderCreatedEvent event, String routingKey, Instant receivedAt) {
        OrderEventDocument document = new OrderEventDocument();
        document.eventId = event.eventId();
        document.eventType = event.eventType();
        document.eventVersion = event.eventVersion();
        document.source = event.source();
        document.timestamp = event.timestamp();
        document.orderId = event.orderId();
        document.customerId = event.customerId();
        document.orderStatus = event.orderStatus();
        document.productId = event.productId();
        document.quantity = event.quantity();
        document.routingKey = routingKey;
        document.receivedAt = receivedAt;
        return document;
    }

    public String getId() { return id; }
    public String getEventId() { return eventId; }
    public String getEventType() { return eventType; }
    public Integer getEventVersion() { return eventVersion; }
    public String getSource() { return source; }
    public Instant getTimestamp() { return timestamp; }
    public Long getOrderId() { return orderId; }
    public Long getCustomerId() { return customerId; }
    public String getOrderStatus() { return orderStatus; }
    public Long getProductId() { return productId; }
    public Integer getQuantity() { return quantity; }
    public Instant getReceivedAt() { return receivedAt; }
    public String getRoutingKey() { return routingKey; }
}
