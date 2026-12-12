package pl.piomin.services.orderevents;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import com.rabbitmq.client.Channel;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Acknowledgement logic of the listener, with a mocked channel and store. */
class OrderCreatedListenerTest {

    private static final long TAG = 42L;
    private static final String VALID = """
            {"eventId":"6f1c2a9e-0000-4000-8000-000000000001","eventType":"order.created","eventVersion":1,
             "source":"order-service","timestamp":"2026-12-11T10:15:30Z","orderId":12,"customerId":1,
             "orderStatus":"ACCEPTED","productId":3,"quantity":2,"someFutureField":"ignored"}
            """;

    private final OrderEventStore store = mock(OrderEventStore.class);
    private final Channel channel = mock(Channel.class);
    private SimpleMeterRegistry registry;
    private OrderCreatedListener listener;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        listener = new OrderCreatedListener(store, registry, 2, Duration.ofMillis(10), Duration.ofMillis(20));
    }

    private static Message message(String body) {
        MessageProperties properties = new MessageProperties();
        properties.setDeliveryTag(TAG);
        properties.setReceivedRoutingKey("order.created");
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }

    private double count(String result) {
        return registry.get("order.events.consumed").tag("result", result).counter().count();
    }

    @Test
    void storedEventIsAcknowledged() throws Exception {
        when(store.store(any(), anyString())).thenReturn(OrderEventStore.Result.STORED);

        listener.onMessage(message(VALID), channel);

        verify(store).store(any(OrderCreatedEvent.class), anyString());
        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
        assertEquals(1.0, count("stored"));
    }

    @Test
    void duplicateEventIsAcknowledgedWithoutError() throws Exception {
        when(store.store(any(), anyString())).thenReturn(OrderEventStore.Result.DUPLICATE);

        listener.onMessage(message(VALID), channel);

        verify(channel).basicAck(TAG, false);
        assertEquals(1.0, count("duplicate"));
    }

    @Test
    void notJsonIsRejectedToDeadLetterWithoutRetry() throws Exception {
        listener.onMessage(message("this is not json"), channel);

        verify(store, never()).store(any(), any());
        verify(channel).basicNack(TAG, false, false);   // requeue=false -> dead-letter exchange
        assertEquals(1.0, count("invalid"));
    }

    @Test
    void missingMandatoryFieldIsRejected() throws Exception {
        listener.onMessage(message(VALID.replace("\"productId\":3,", "")), channel);

        verify(store, never()).store(any(), any());
        verify(channel).basicNack(TAG, false, false);
    }

    @Test
    void mongoFailureIsRetriedThenDeadLettered() throws Exception {
        when(store.store(any(), anyString())).thenThrow(new DataAccessResourceFailureException("mongo down"));

        listener.onMessage(message(VALID), channel);

        verify(store, times(3)).store(any(), anyString());   // 1 try + 2 retries
        verify(channel).basicNack(TAG, false, false);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
        assertEquals(1.0, count("failed"));
    }

    @Test
    void transientMongoFailureRecovers() throws Exception {
        when(store.store(any(), anyString()))
                .thenThrow(new DataAccessResourceFailureException("blip"))
                .thenReturn(OrderEventStore.Result.STORED);

        listener.onMessage(message(VALID), channel);

        verify(store, times(2)).store(any(), anyString());
        verify(channel).basicAck(TAG, false);
        assertEquals(1.0, count("stored"));
    }
}
