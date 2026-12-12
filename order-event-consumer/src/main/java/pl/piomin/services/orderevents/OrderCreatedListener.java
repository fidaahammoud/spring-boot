package pl.piomin.services.orderevents;

import java.io.IOException;
import java.time.Duration;

import com.rabbitmq.client.Channel;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Consumes the "order.created" queue with MANUAL acknowledgements:
 * <ul>
 *   <li>stored (or already stored: duplicate eventId) -> basicAck</li>
 *   <li>invalid message (not JSON, missing field) -> basicNack(requeue=false), no retry:
 *       RabbitMQ dead-letters it to order.created.dlq</li>
 *   <li>MongoDB error -> retried with exponential backoff; when the retries are exhausted ->
 *       basicNack(requeue=false) -> order.created.dlq (replay procedure: docs/operations.md)</li>
 * </ul>
 * A message is acknowledged only AFTER MongoDB has confirmed the write: if this service stops
 * in the middle, RabbitMQ redelivers the message and the unique index on eventId absorbs the
 * duplicate.
 */
@Component
public class OrderCreatedListener {

    private static final Logger LOGGER = LoggerFactory.getLogger(OrderCreatedListener.class);

    private final OrderEventStore store;
    private final ObjectMapper mapper;
    private final RetryTemplate retryTemplate;
    private final MeterRegistry meterRegistry;
    private final Timer storeTimer;

    public OrderCreatedListener(OrderEventStore store,
                                MeterRegistry meterRegistry,
                                @Value("${order-events.retry.max-retries:4}") long maxRetries,
                                @Value("${order-events.retry.initial-delay:1s}") Duration initialDelay,
                                @Value("${order-events.retry.max-delay:10s}") Duration maxDelay) {
        this.store = store;
        this.meterRegistry = meterRegistry;
        // Tolerant reader: fields added later by the producer are ignored.
        this.mapper = JsonMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
        this.retryTemplate = new RetryTemplate(RetryPolicy.builder()
                .includes(DataAccessException.class)        // MongoDB errors only
                .maxRetries(maxRetries)
                .delay(initialDelay)
                .multiplier(2)
                .maxDelay(maxDelay)
                .build());
        this.storeTimer = Timer.builder("order.events.store")
                .description("Time to store one event in MongoDB (retries included)")
                .register(meterRegistry);
    }

    private Counter consumed(String result) {
        return Counter.builder("order.events.consumed")
                .description("order.created messages handled, by result")
                .tag("result", result)
                .register(meterRegistry);
    }

    @RabbitListener(id = "order-created-listener", queues = "${order-events.queue:order.created}", ackMode = "MANUAL")
    public void onMessage(Message message, Channel channel) throws IOException {
        MessageProperties properties = message.getMessageProperties();
        long deliveryTag = properties.getDeliveryTag();

        OrderCreatedEvent event;
        try {
            event = parse(message);
        } catch (InvalidEventException e) {
            LOGGER.error("Invalid message rejected to the dead-letter queue (messageId={}, redelivered={}): {}",
                    properties.getMessageId(), properties.isRedelivered(), e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            consumed("invalid").increment();
            return;
        }

        try {
            OrderEventStore.Result result = storeTimer.recordCallable(
                    () -> retryTemplate.execute(() -> store.store(event, properties.getReceivedRoutingKey())));
            channel.basicAck(deliveryTag, false);
            if (result == OrderEventStore.Result.DUPLICATE) {
                LOGGER.warn("Duplicate event ignored (already stored): eventId={}, orderId={}", event.eventId(), event.orderId());
                consumed("duplicate").increment();
            } else {
                LOGGER.info("Event stored: eventId={}, orderId={}, productId={}, quantity={}",
                        event.eventId(), event.orderId(), event.productId(), event.quantity());
                consumed("stored").increment();
            }
        } catch (Exception e) {
            Throwable cause = e instanceof RetryException && e.getCause() != null ? e.getCause() : e;
            LOGGER.error("Event NOT stored after retries, sent to the dead-letter queue: eventId={}, orderId={}: {}",
                    event.eventId(), event.orderId(), cause.toString());
            channel.basicNack(deliveryTag, false, false);
            consumed("failed").increment();
        }
    }

    private OrderCreatedEvent parse(Message message) {
        OrderCreatedEvent event;
        try {
            event = mapper.readValue(message.getBody(), OrderCreatedEvent.class);
        } catch (JacksonException e) {
            throw new InvalidEventException("body is not a valid order.created JSON document: " + e.getOriginalMessage(), e);
        }
        if (event == null) {
            throw new InvalidEventException("empty body");
        }
        event.validate();
        return event;
    }
}
