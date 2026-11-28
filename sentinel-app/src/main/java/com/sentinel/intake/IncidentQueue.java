package com.sentinel.intake;

import java.util.UUID;
import java.util.function.Consumer;

/**
 * Hands incident ids from intake to workers. In-memory for now; the interface is all callers see,
 * so a Kafka or RabbitMQ implementation can replace it. Losing the queue loses nothing: the
 * incident rows are durable and are re-enqueued on startup.
 */
public interface IncidentQueue {

    void enqueue(UUID incidentId);

    /** Starts delivering ids to the handler. Called once. */
    void consume(Consumer<UUID> handler);
}
