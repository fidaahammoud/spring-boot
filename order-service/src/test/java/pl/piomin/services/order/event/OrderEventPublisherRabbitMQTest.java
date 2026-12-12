package pl.piomin.services.order.event;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import pl.piomin.services.order.model.Order;
import pl.piomin.services.order.model.OrderStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Publisher against a real RabbitMQ (same image as docker-compose.yml) with the project's real
 * topology (rabbitmq/init/definitions.json): exchange -> binding -> quorum queue.
 */
@Testcontainers
class OrderEventPublisherRabbitMQTest {

    @Container
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.4.1-management");

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private CachingConnectionFactory connectionFactory;
    private RabbitTemplate template;
    private OrderEventPublisher publisher;

    @BeforeAll
    static void importTopology() throws Exception {
        // Same import as the rabbitmq-init job of docker-compose.yml.
        Path definitions = Path.of("..", "rabbitmq", "init", "definitions.json");
        String auth = Base64.getEncoder().encodeToString(
                (rabbit.getAdminUsername() + ":" + rabbit.getAdminPassword()).getBytes());
        HttpResponse<String> response = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build().send(
                HttpRequest.newBuilder(URI.create(rabbit.getHttpUrl() + "/api/definitions"))
                        .header("Authorization", "Basic " + auth)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofFile(definitions))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(204, response.statusCode(), response.body());
    }

    @BeforeEach
    void setUp() {
        connectionFactory = new CachingConnectionFactory(rabbit.getHost(), rabbit.getAmqpPort());
        connectionFactory.setUsername(rabbit.getAdminUsername());
        connectionFactory.setPassword(rabbit.getAdminPassword());
        connectionFactory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.SIMPLE);
        connectionFactory.setPublisherReturns(true);
        template = new RabbitTemplate(connectionFactory);
        template.setMandatory(true);
        publisher = new OrderEventPublisher(template, mapper, new SimpleMeterRegistry(),
                Clock.systemUTC(), "orders", "order.created", Duration.ofSeconds(5));
    }

    @AfterEach
    void tearDown() {
        template.execute(channel -> channel.queuePurge("order.created"));
        connectionFactory.destroy();
    }

    @Test
    void eventReachesTheOrderCreatedQueue() throws Exception {
        Order order = new Order();
        order.setId(100L);
        order.setCustomerId(3L);
        order.setStatus(OrderStatus.ACCEPTED);
        order.setProductIds(List.of(4L, 4L, 4L));

        assertEquals(1, publisher.publishOrderCreated(order));

        Message message = template.receive("order.created", 5000);
        assertNotNull(message, "no message in queue order.created");
        assertEquals(MessageDeliveryMode.PERSISTENT, message.getMessageProperties().getReceivedDeliveryMode());
        JsonNode event = mapper.readTree(message.getBody());
        assertEquals(100L, event.get("orderId").asLong());
        assertEquals(4L, event.get("productId").asLong());
        assertEquals(3, event.get("quantity").asInt());
        assertEquals(event.get("eventId").asString(), message.getMessageProperties().getMessageId());
        assertNull(template.receive("order.created.dlq", 500), "nothing must be dead-lettered");
    }

    @Test
    void unreachableBrokerDoesNotThrow() {
        CachingConnectionFactory deadFactory = new CachingConnectionFactory("127.0.0.1", 1); // nothing listens
        deadFactory.setConnectionTimeout(1000);
        deadFactory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.SIMPLE);
        OrderEventPublisher deadPublisher = new OrderEventPublisher(new RabbitTemplate(deadFactory), mapper,
                new SimpleMeterRegistry(), Clock.systemUTC(), "orders", "order.created", Duration.ofSeconds(2));
        Order order = new Order();
        order.setId(1L);
        order.setProductIds(List.of(1L));

        assertEquals(0, deadPublisher.publishOrderCreated(order));
        deadFactory.destroy();
    }
}
