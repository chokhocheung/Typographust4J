package com.typographust.font.io;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages a session-scoped temporary directory and shared read-only {@link FileChannel}s.
 * Uses {@code FileChannel.read(dst, pos)} instead of {@code MappedByteBuffer} so temp files
 * can be deleted reliably on Windows without waiting for GC.
 */
public final class TempStore implements AutoCloseable {
    private final Path dir;
    private final AtomicInteger counter = new AtomicInteger();
    private final Map<Path, FileChannel> openReadChannels = new ConcurrentHashMap<>();
    private final Thread shutdownHook;
    private volatile boolean closed;

    public TempStore() throws IOException {
        this("typographust4j-");
    }

    public TempStore(String prefix) throws IOException {
        this.dir = Files.createTempDirectory(prefix);
        this.shutdownHook = new Thread(this::closeQuietly, "typographust4j-temp-cleanup");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
    }

    public Path directory() {
        return dir;
    }

    /** Creates a unique temp file path inside this session's directory. */
    public Path newTempFile(String prefix, String suffix) {
        if (closed) throw new IllegalStateException("TempStore is already closed.");
        String name = prefix + "-" + counter.incrementAndGet() + suffix;
        return dir.resolve(name);
    }

    /** Returns a shared thread-safe read-only channel for the given file path. */
    public FileChannel openRead(Path path) throws IOException {
        if (closed) throw new IllegalStateException("TempStore is already closed.");
        Path normalized = path.toAbsolutePath().normalize();
        FileChannel existing = openReadChannels.get(normalized);
        if (existing != null && existing.isOpen()) return existing;

        synchronized (openReadChannels) {
            existing = openReadChannels.get(normalized);
            if (existing != null && existing.isOpen()) return existing;
            FileChannel ch = FileChannel.open(normalized, StandardOpenOption.READ);
            openReadChannels.put(normalized, ch);
            return ch;
        }
    }

    /** Closes and deletes a single temp file created by this store. */
    public void deleteTemp(Path path) {
        if (path == null) return;
        Path normalized = path.toAbsolutePath().normalize();
        FileChannel ch = openReadChannels.remove(normalized);
        if (ch != null) {
            try {
                ch.close();
            } catch (IOException ignored) {
            }
        }
        try {
            Files.deleteIfExists(normalized);
        } catch (IOException ignored) {
        }
    }

    public long usableSpaceBytes() {
        try {
            return Files.getFileStore(dir).getUsableSpace();
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException ignored) {
            // Already shutting down
        }
        closeQuietly();
    }

    private void closeQuietly() {
        for (FileChannel ch : openReadChannels.values()) {
            try {
                ch.close();
            } catch (IOException ignored) {
            }
        }
        openReadChannels.clear();
        if (!Files.exists(dir)) return;
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException ignored) {
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path d, IOException exc) {
                    try {
                        Files.deleteIfExists(d);
                    } catch (IOException ignored) {
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
    }
}
