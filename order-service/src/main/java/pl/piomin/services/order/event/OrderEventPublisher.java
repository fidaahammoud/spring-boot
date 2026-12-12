package pl.piomin.services.order.event;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import pl.piomin.services.order.model.Order;
import tools.jackson.databind.ObjectMapper;

/**
 * Publishes an {@code order.created} event to RabbitMQ for each product of a newly created order.
 * <p>
 * order-service never writes to MongoDB: the events go to the "orders" exchange only, and the
 * order-event-consumer service stores them (see docs/broker.md).
 * <p>
 * Reliability: messages are persistent, published with the mandatory flag (an unroutable message
 * is reported, not silently dropped) and confirmed by the broker (publisher confirms) before the
 * method returns. A broker failure never breaks the order creation: the error is logged and
 * counted ({@code order_events_published_total{result="failure"}}), and the order is still
 * returned to the client.
 */
@Component
public class OrderEventPublisher {

    private static final Logger LOGGER = LoggerFactory.getLogger(OrderEventPublisher.class);
    static final String SOURCE = "order-service";

    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final String exchange;
    private final String routingKey;
    private final long confirmTimeoutMillis;
    private final Counter publishedCounter;
    private final Counter failedCounter;

    public OrderEventPublisher(RabbitTemplate rabbitTemplate,
                               ObjectMapper mapper,
                               MeterRegistry meterRegistry,
                               Clock clock,
                               @Value("${order-events.exchange:orders}") String exchange,
                               @Value("${order-events.routing-key:order.created}") String routingKey,
                               @Value("${order-events.confirm-timeout:5s}") Duration confirmTimeout) {
        this.rabbitTemplate = rabbitTemplate;
        this.mapper = mapper;
        this.clock = clock;
        this.exchange = exchange;
        this.routingKey = routingKey;
        this.confirmTimeoutMillis = confirmTimeout.toMillis();
        this.publishedCounter = counter(meterRegistry, "success");
        this.failedCounter = counter(meterRegistry, "failure");
        // Mandatory messages that match no queue come back here (e.g. queue or binding deleted).
        rabbitTemplate.setReturnsCallback(returned -> {
            LOGGER.error("Event NOT routed to any queue (exchange={}, routingKey={}, reply={} {}): messageId={}",
                    returned.getExchange(), returned.getRoutingKey(), returned.getReplyCode(),
                    returned.getReplyText(), returned.getMessage().getMessageProperties().getMessageId());
            counter(meterRegistry, "unroutable").increment();
        });
    }

    private static Counter counter(MeterRegistry registry, String result) {
        return Counter.builder("order.events.published")
                .description("order.created events sent to RabbitMQ, by result")
                .tag("event_type", OrderCreatedEvent.EVENT_TYPE)
                .tag("result", result)
                .register(registry);
    }

    /**
     * Publishes one event per distinct product of the order (quantity = number of occurrences
     * of the product id in the order).
     *
     * @return the number of events confirmed by the broker
     */
    public int publishOrderCreated(Order order) {
        if (order == null || order.getId() == null || order.getProductIds() == null) {
            LOGGER.warn("No order.created event: order without id or products");
            return 0;
        }
        Map<Long, Integer> quantities = new LinkedHashMap<>();
        order.getProductIds().stream()
                .filter(Objects::nonNull)
                .forEach(productId -> quantities.merge(productId, 1, Integer::sum));

        Instant now = clock.instant();
        String status = order.getStatus() != null ? order.getStatus().name() : null;
        int published = 0;
        for (Map.Entry<Long, Integer> line : quantities.entrySet()) {
            OrderCreatedEvent event = new OrderCreatedEvent(
                    UUID.randomUUID().toString(), OrderCreatedEvent.EVENT_TYPE, OrderCreatedEvent.VERSION,
                    SOURCE, now, order.getId(), order.getCustomerId(), status,
                    line.getKey(), line.getValue());
            if (send(event)) {
                published++;
            }
        }
        return published;
    }

    private boolean send(OrderCreatedEvent event) {
        try {
            Message message = toMessage(event);
            rabbitTemplate.invoke(operations -> {
                operations.send(exchange, routingKey, message);
                // Throws if the broker does not confirm (nack or timeout).
                operations.waitForConfirmsOrDie(confirmTimeoutMillis);
                return null;
            });
            publishedCounter.increment();
            LOGGER.info("Event published: {}", mapper.writeValueAsString(event));
            return true;
        } catch (RuntimeException e) {
            // RabbitMQ down, unknown host, timeout, nack...: the order itself is already saved.
            failedCounter.increment();
            LOGGER.error("Could not publish {} event {} (orderId={}, productId={}) to exchange '{}': {}",
                    event.eventType(), event.eventId(), event.orderId(), event.productId(), exchange,
                    e.toString());
            return false;
        }
    }

    private Message toMessage(OrderCreatedEvent event) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding("UTF-8");
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);   // survives a broker restart
        properties.setMessageId(event.eventId());
        properties.setType(event.eventType());
        properties.setAppId(SOURCE);
        properties.setTimestamp(Date.from(event.timestamp()));
        return new Message(mapper.writeValueAsBytes(event), properties);
    }
}
