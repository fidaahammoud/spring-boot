package pl.piomin.services.order.event;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import pl.piomin.services.order.model.Order;
import pl.piomin.services.order.model.OrderStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit tests of the publisher (no broker): message content, quantities, error handling. */
class OrderEventPublisherTest {

    private static final Instant NOW = Instant.parse("2026-12-11T10:15:30Z");

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final RabbitOperations operations = mock(RabbitOperations.class);
    private final List<Message> sent = new ArrayList<>();
    private SimpleMeterRegistry meterRegistry;
    private OrderEventPublisher publisher;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        publisher = new OrderEventPublisher(rabbitTemplate, mapper, meterRegistry,
                Clock.fixed(NOW, ZoneOffset.UTC), "orders", "order.created", Duration.ofSeconds(5));
        // invoke(...) runs the callback on a mocked channel-scoped RabbitOperations.
        when(rabbitTemplate.invoke(any())).thenAnswer(invocation -> {
            RabbitOperations.OperationsCallback<?> callback = invocation.getArgument(0);
            return callback.doInRabbit(operations);
        });
        doAnswer(invocation -> sent.add(invocation.getArgument(2)))
                .when(operations).send(eq("orders"), eq("order.created"), any(Message.class));
    }

    private static Order order(Long id, Long... productIds) {
        Order order = new Order();
        order.setId(id);
        order.setCustomerId(7L);
        order.setStatus(OrderStatus.ACCEPTED);
        order.setProductIds(List.of(productIds));
        return order;
    }

    @Test
    void publishesOneEventPerProductWithQuantities() throws Exception {
        int published = publisher.publishOrderCreated(order(42L, 1L, 2L, 1L));

        assertEquals(2, published);
        assertEquals(2, sent.size());
        JsonNode first = mapper.readTree(new String(sent.get(0).getBody(), StandardCharsets.UTF_8));
        assertEquals("order.created", first.get("eventType").asString());
        assertEquals(42L, first.get("orderId").asLong());
        assertEquals(1L, first.get("productId").asLong());
        assertEquals(2, first.get("quantity").asInt());
        assertEquals(7L, first.get("customerId").asLong());
        assertEquals("ACCEPTED", first.get("orderStatus").asString());
        assertEquals("2026-12-11T10:15:30Z", first.get("timestamp").asString());
        assertEquals(1, first.get("eventVersion").asInt());
        JsonNode second = mapper.readTree(sent.get(1).getBody());
        assertEquals(2L, second.get("productId").asLong());
        assertEquals(1, second.get("quantity").asInt());
        assertNotEquals(first.get("eventId").asString(), second.get("eventId").asString());
        verify(operations, org.mockito.Mockito.times(2)).waitForConfirmsOrDie(5000L);
        assertEquals(2.0, meterRegistry.get("order.events.published").tag("result", "success").counter().count());
    }

    @Test
    void messagesArePersistentJsonWithEventIdAsMessageId() throws Exception {
        publisher.publishOrderCreated(order(1L, 3L));

        Message message = sent.get(0);
        JsonNode body = mapper.readTree(message.getBody());
        assertEquals(MessageDeliveryMode.PERSISTENT, message.getMessageProperties().getDeliveryMode());
        assertEquals("application/json", message.getMessageProperties().getContentType());
        assertEquals(body.get("eventId").asString(), message.getMessageProperties().getMessageId());
        assertEquals("order.created", message.getMessageProperties().getType());
        assertEquals("order-service", message.getMessageProperties().getAppId());
    }

    @Test
    void brokerDownDoesNotThrowAndIsCounted() {
        doThrow(new AmqpConnectException(new java.net.ConnectException("refused"))).when(rabbitTemplate).invoke(any());

        int published = publisher.publishOrderCreated(order(5L, 1L, 2L));

        assertEquals(0, published);
        assertEquals(2.0, meterRegistry.get("order.events.published").tag("result", "failure").counter().count());
    }

    @Test
    void missingConfirmationIsAFailure() {
        doAnswer(invocation -> { throw new org.springframework.amqp.AmqpTimeoutException("no confirm"); })
                .when(operations).waitForConfirmsOrDie(anyLong());

        assertEquals(0, publisher.publishOrderCreated(order(6L, 1L)));
        assertEquals(1.0, meterRegistry.get("order.events.published").tag("result", "failure").counter().count());
    }

    @Test
    void orderWithoutIdOrProductsPublishesNothing() {
        assertEquals(0, publisher.publishOrderCreated(null));
        assertEquals(0, publisher.publishOrderCreated(order(null, 1L)));
        Order noProducts = order(9L);
        noProducts.setProductIds(null);
        assertEquals(0, publisher.publishOrderCreated(noProducts));
        verify(operations, never()).send(anyString(), anyString(), any(Message.class));
    }
}
