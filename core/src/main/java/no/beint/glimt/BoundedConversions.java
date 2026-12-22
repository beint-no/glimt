package no.beint.glimt;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/** Shared admission, snapshot and shutdown logic for the public async converters. */
final class BoundedConversions {
    private final Function<byte[], ConvertedImage> converter;
    private final long maxInputBytes, maxRetainedBytes;
    private final ThreadPoolExecutor executor;
    private final AtomicLong retained = new AtomicLong();

    BoundedConversions(Function<byte[], ConvertedImage> converter, long maxInputBytes, String threadPrefix,
                       int parallelism, int queuedTasks, long retainedInputBytes) {
        if (parallelism < 1 || parallelism > 256 || queuedTasks < 0 || retainedInputBytes < 1)
            throw new IllegalArgumentException("Invalid async limits");
        this.converter = converter;
        this.maxInputBytes = maxInputBytes;
        maxRetainedBytes = retainedInputBytes;
        BlockingQueue<Runnable> queue = queuedTasks == 0 ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(queuedTasks);
        executor = new ThreadPoolExecutor(parallelism, parallelism, 0, TimeUnit.MILLISECONDS, queue,
            Thread.ofPlatform().name(threadPrefix, 0).daemon(true).factory(), new ThreadPoolExecutor.AbortPolicy());
    }

    CompletableFuture<ConvertedImage> submit(byte[] input) {
        Objects.requireNonNull(input, "input");
        if (input.length < 1) return CompletableFuture.failedFuture(new ImageException(ImageException.Reason.INVALID_INPUT, "Invalid input size"));
        if (input.length > maxInputBytes) return CompletableFuture.failedFuture(new ImageException(ImageException.Reason.LIMITS_EXCEEDED, "Invalid input size"));
        if (executor.isShutdown()) return CompletableFuture.failedFuture(new RejectedExecutionException("Glimt async converter is closed"));
        long size = input.length;
        while (true) {
            long previous = retained.get();
            if (size > maxRetainedBytes - previous) return CompletableFuture.failedFuture(new RejectedExecutionException("Glimt retained input byte limit exceeded"));
            if (retained.compareAndSet(previous, previous + size)) break;
        }
        CompletableFuture<ConvertedImage> future = new CompletableFuture<>();
        try {
            byte[] snapshot = input.clone();
            executor.execute(() -> {
                // Cancellation or a timeout can finish a future while it waits
                // in the queue. Active native work still runs to completion.
                if (future.isDone()) {
                    retained.addAndGet(-size);
                    return;
                }
                ConvertedImage converted;
                try {
                    converted = converter.apply(snapshot);
                } catch (Throwable error) {
                    retained.addAndGet(-size);
                    future.completeExceptionally(error);
                    if (error instanceof VirtualMachineError fatal) throw fatal;
                    return;
                }
                retained.addAndGet(-size);
                future.complete(converted);
            });
        } catch (RuntimeException | Error error) {
            retained.addAndGet(-size);
            if (error instanceof Error fatal) throw fatal;
            future.completeExceptionally(error);
        }
        return future;
    }

    long retainedInputBytes() { return retained.get(); }

    void close() {
        executor.shutdown();
        boolean interrupted = false;
        // ExecutorService.close() invokes shutdownNow() on interruption, which
        // would silently discard queued tasks and leave their futures unresolved.
        while (!executor.isTerminated()) {
            try { executor.awaitTermination(1, TimeUnit.DAYS); }
            catch (InterruptedException exception) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
