package pl.piomin.services.orderevents;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.bson.Document;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End to end inside the service: real RabbitMQ (project topology from
 * rabbitmq/init/definitions.json) -> listener -> real MongoDB (same images as docker-compose.yml).
 */
@SpringBootTest(properties = {
        "spring.cloud.consul.enabled=false",
        "spring.cloud.consul.config.enabled=false",
        "spring.config.import=",
        "order-events.retry.initial-delay=10ms"
})
@Testcontainers
class OrderEventConsumerIntegrationTest {

    @Container
    @ServiceConnection
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.4.1-management");

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8.0.40");

    @Autowired
    RabbitTemplate rabbitTemplate;   // connected with the container's admin user in this test
    @Autowired
    MongoTemplate mongoTemplate;

    @BeforeAll
    static void importTopology() throws Exception {
        String auth = Base64.getEncoder().encodeToString(
                (rabbit.getAdminUsername() + ":" + rabbit.getAdminPassword()).getBytes());
        HttpResponse<String> response = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build().send(
                HttpRequest.newBuilder(URI.create(rabbit.getHttpUrl() + "/api/definitions"))
                        .header("Authorization", "Basic " + auth)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofFile(Path.of("..", "rabbitmq", "init", "definitions.json")))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(204, response.statusCode(), response.body());
    }

    @BeforeEach
    void clean() {
        mongoTemplate.remove(new Query(), OrderEventDocument.class);
        rabbitTemplate.execute(channel -> channel.queuePurge("order.created.dlq"));
    }

    private static String event(String eventId, long orderId) {
        return """
                {"eventId":"%s","eventType":"order.created","eventVersion":1,"source":"order-service",
                 "timestamp":"2026-12-11T10:15:30Z","orderId":%d,"customerId":1,"orderStatus":"ACCEPTED",
                 "productId":3,"quantity":2}
                """.formatted(eventId, orderId);
    }

    private void publish(String body) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        rabbitTemplate.send("orders", "order.created", new Message(body.getBytes(StandardCharsets.UTF_8), properties));
    }

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(100);
        }
        throw new AssertionError("timed out waiting for: " + what);
    }

    private long countByEventId(String eventId) {
        return mongoTemplate.count(Query.query(Criteria.where("eventId").is(eventId)), OrderEventDocument.class);
    }

    @Test
    void eventIsStoredInMongo() throws Exception {
        String eventId = UUID.randomUUID().toString();
        publish(event(eventId, 12));

        await(() -> countByEventId(eventId) == 1, "event in MongoDB");
        OrderEventDocument stored = mongoTemplate.findOne(
                Query.query(Criteria.where("eventId").is(eventId)), OrderEventDocument.class);
        assertNotNull(stored);
        assertEquals(12L, stored.getOrderId());
        assertEquals(3L, stored.getProductId());
        assertEquals(2, stored.getQuantity());
        assertEquals("order.created", stored.getRoutingKey());
        assertNotNull(stored.getReceivedAt());
    }

    @Test
    void sameEventTwiceIsStoredOnce() throws Exception {
        String eventId = UUID.randomUUID().toString();
        publish(event(eventId, 13));
        publish(event(eventId, 13));
        String marker = UUID.randomUUID().toString();
        publish(event(marker, 14));       // processed after both copies (single consumer, FIFO)

        await(() -> countByEventId(marker) == 1, "marker event");
        assertEquals(1, countByEventId(eventId));
    }

    @Test
    void invalidMessageGoesToDeadLetterQueue() throws Exception {
        publish("{ not json");

        Message dead = null;
        for (int i = 0; i < 50 && dead == null; i++) {
            dead = rabbitTemplate.receive("order.created.dlq", 100);
        }
        assertNotNull(dead, "message in order.created.dlq");
        assertEquals("{ not json", new String(dead.getBody(), StandardCharsets.UTF_8));
        assertEquals(0, mongoTemplate.count(new Query(), OrderEventDocument.class));
    }

    @Test
    void uniqueIndexOnEventIdExists() {
        boolean unique = mongoTemplate.getCollection("order_events").listIndexes().into(new java.util.ArrayList<Document>())
                .stream().anyMatch(index -> "eventId_unique".equals(index.getString("name"))
                        && Boolean.TRUE.equals(index.getBoolean("unique")));
        assertTrue(unique, "unique index eventId_unique");
    }
}
