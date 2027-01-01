package com.typographust.app;

import com.typographust.font.FontBuilder;
import com.typographust.font.SourceFont;
import com.typographust.font.synthesis.AxisModels;
import com.typographust.font.io.TempStore;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/**
 * Debounced background build scheduler (260ms) with ticket-based cooperative cancellation.
 * Newer edits immediately invalidate in-flight builds so large CJK rebuilds never stall the UI.
 */
public final class BuildScheduler implements AutoCloseable {
    private static final long DEBOUNCE_MS = 260;

    private final TempStore tempStore;
    private final ScheduledExecutorService debounceExec;
    private final ExecutorService buildExec;
    private final AtomicLong ticketCounter = new AtomicLong();
    private ScheduledFuture<?> pendingTask;

    public sealed interface BuildOutcome permits BuildOutcome.Built, BuildOutcome.Failed {
        long ticket();

        record Built(long ticket, FontBuilder.BuildResult result) implements BuildOutcome {}

        record Failed(long ticket, String message, Path staleFile) implements BuildOutcome {}
    }

    public BuildScheduler(TempStore tempStore) {
        this.tempStore = tempStore;
        this.debounceExec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "typographust4j-debounce");
            t.setDaemon(true);
            return t;
        });
        this.buildExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "typographust4j-builder");
            t.setDaemon(true);
            return t;
        });
    }

    /** Schedules a debounced variable-font preview build and returns its ticket id. */
    public synchronized long scheduleBuild(
            SourceFont source,
            FontBuilder.BuildOptions options,
            Consumer<BuildOutcome> onEdt) {
        if (pendingTask != null) pendingTask.cancel(false);
        long ticket = ticketCounter.incrementAndGet();

        pendingTask = debounceExec.schedule(() -> buildExec.submit(() -> {
            if (ticket != ticketCounter.get()) return;
            Path target = tempStore.newTempFile("preview-" + ticket, ".ttf");
            try {
                FontBuilder.BuildResult result = FontBuilder.buildVariableFont(
                        source, options, target, tempStore, () -> ticket != ticketCounter.get());
                if (ticket != ticketCounter.get()) {
                    tempStore.deleteTemp(target);
                    return;
                }
                SwingUtilities.invokeLater(() -> onEdt.accept(new BuildOutcome.Built(ticket, result)));
            } catch (CancellationException _) {
                tempStore.deleteTemp(target);
            } catch (IOException | RuntimeException e) {
                tempStore.deleteTemp(target);
                if (ticket != ticketCounter.get()) return;
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                SwingUtilities.invokeLater(() -> onEdt.accept(new BuildOutcome.Failed(ticket, msg, target)));
            }
        }), DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        return ticket;
    }

    public synchronized void cancelAll() {
        ticketCounter.incrementAndGet();
        if (pendingTask != null) {
            pendingTask.cancel(false);
            pendingTask = null;
        }
    }

    public long latestTicket() {
        return ticketCounter.get();
    }

    @Override
    public void close() {
        cancelAll();
        debounceExec.shutdownNow();
        buildExec.shutdownNow();
    }
}
