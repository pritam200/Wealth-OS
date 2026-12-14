package com.marketai.sync.service;

import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.stereotype.Component;

/**
 * Tells long-running ingestion loops that the application is going down.
 *
 * Once the context starts closing, the EntityManagerFactory and connection pool are about to be
 * closed under whatever is still running. A loop that kept going would fail every remaining item
 * with "EntityManagerFactory is closed" and record each one as failed. Loops check
 * {@link #isStopping()} between items and stop cleanly instead, leaving the unprocessed work
 * untouched so it is picked up on the next start.
 */
@Component
public class ShutdownSignal implements ApplicationListener<ContextClosedEvent> {

    private volatile boolean stopping;

    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        stopping = true;
    }

    public void markStopping() {
        stopping = true;
    }

    public boolean isStopping() {
        return stopping;
    }

    /**
     * True when the thread was interrupted, the application is stopping, or {@code e} was caused
     * by either — i.e. the failure says nothing about the item being processed and must not be
     * recorded against it.
     */
    public boolean isShutdownFailure(Throwable e) {
        if (stopping || Thread.currentThread().isInterrupted()) return true;
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof InterruptedException || t instanceof java.nio.channels.ClosedByInterruptException) return true;
            if (t instanceof IllegalStateException && t.getMessage() != null
                && (t.getMessage().contains("EntityManagerFactory is closed")
                    || t.getMessage().contains("EntityManager is closed"))) return true;
            if (t.getCause() == t) break;
        }
        return false;
    }
}
