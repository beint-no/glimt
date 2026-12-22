package no.beint.glimt;

import java.util.concurrent.CompletableFuture;

/** Bounded JPEG conversion executor. Rejection is immediate and input is snapshotted. */
public final class AsyncJpegConverter implements AutoCloseable {
    private final BoundedConversions conversions;

    AsyncJpegConverter(JpegConverter converter, int parallelism, int queuedTasks, long retainedInputBytes) {
        conversions = new BoundedConversions(converter::convert, converter.limits().maxInputBytes(), "glimt-jpeg-",
            parallelism, queuedTasks, retainedInputBytes);
    }

    /**
     * Admits a conversion and snapshots its input before returning.
     * Limits include queued and currently executing input copies.
     *
     * @param input compressed image bytes
     * @return a future completed with the converted JPEG, or exceptionally when rejected or conversion fails
     */
    public CompletableFuture<ConvertedImage> convert(byte[] input) { return conversions.submit(input); }

    /**
     * Reports current input-memory pressure.
     * @return the number of input bytes retained by queued and active conversions
     */
    public long retainedInputBytes() { return conversions.retainedInputBytes(); }

    /**
     * Stops admission and waits for all admitted work, restoring the caller's interrupt flag afterward.
     * Active native calls cannot be interrupted safely. Do not close from this executor's own callback.
     */
    @Override
    public void close() { conversions.close(); }
}
