package pl.piomin.services.orderevents;

import java.time.Clock;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/** Writes events to MongoDB. The unique index on eventId makes the write idempotent. */
@Component
public class OrderEventStore {

    public enum Result { STORED, DUPLICATE }

    private final MongoTemplate mongoTemplate;
    private final Clock clock;

    public OrderEventStore(MongoTemplate mongoTemplate, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.clock = clock;
    }

    /**
     * @return STORED, or DUPLICATE if an event with the same eventId is already stored
     * @throws org.springframework.dao.DataAccessException on any other MongoDB error (retried by the caller)
     */
    public Result store(OrderCreatedEvent event, String routingKey) {
        try {
            // insert (not save): never overwrites, fails with a duplicate key error instead.
            mongoTemplate.insert(OrderEventDocument.from(event, routingKey, clock.instant()));
            return Result.STORED;
        } catch (DuplicateKeyException e) {
            return Result.DUPLICATE;
        }
    }
}
