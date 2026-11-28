package com.sentinel.intake;

import jakarta.annotation.PreDestroy;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Bounded workers over an unbounded in-memory queue. A handler failure is logged and does not stop the worker. */
@Component
public class InMemoryIncidentQueue implements IncidentQueue {

    private static final Logger log = LoggerFactory.getLogger(InMemoryIncidentQueue.class);

    private final LinkedBlockingQueue<UUID> queue = new LinkedBlockingQueue<>();
    private final ExecutorService workers;
    private final int workerCount;
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile boolean running = true;

    public InMemoryIncidentQueue(@Value("${sentinel.queue.workers:2}") int workerCount) {
        this.workerCount = workerCount;
        this.workers = Executors.newFixedThreadPool(workerCount, r -> {
            Thread t = new Thread(r, "incident-worker");
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public void enqueue(UUID incidentId) {
        queue.add(incidentId);
    }

    @Override
    public void consume(Consumer<UUID> handler) {
        if (!started.compareAndSet(false, true)) {
            throw new IllegalStateException("queue consumer already started");
        }
        for (int i = 0; i < workerCount; i++) {
            workers.submit(() -> {
                while (running) {
                    UUID id;
                    try {
                        id = queue.poll(500, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (id == null) {
                        continue;
                    }
                    try {
                        handler.accept(id);
                    } catch (RuntimeException e) {
                        log.error("incident {} handler failed", id, e);
                    }
                }
            });
        }
    }

    @PreDestroy
    void stop() throws InterruptedException {
        running = false;
        workers.shutdown();
        workers.awaitTermination(10, TimeUnit.SECONDS);
    }
}
