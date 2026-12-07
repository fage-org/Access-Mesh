package cn.ac.fage.accessmesh.testsupport;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;

/** Cross-process test slot; the channel and lock remain reachable until this JVM exits. */
public final class TestForkSlot {
    /** Longest wait for a free slot when every slot is taken; {@code -Dit.slotWaitMillis=0} restores fail-fast. */
    private static final long SLOT_WAIT_MILLIS = Long.getLong("it.slotWaitMillis", 900_000L);
    private static final long POLL_MILLIS = 500L;
    private static final long NOTICE_INTERVAL_SECONDS = 30L;
    private static FileChannel channel;
    private static FileLock lock;
    private static final int NUMBER = acquire();

    private TestForkSlot() {}

    public static int number() {
        return NUMBER;
    }

    private static int acquire() {
        String explicit = System.getProperty("it.forkNumber");
        if (explicit != null && !explicit.isBlank()) {
            final int value;
            try {
                value = Integer.parseInt(explicit.trim());
            } catch (NumberFormatException e) {
                throw new IllegalStateException("it.forkNumber must be an integer from 1 to 4", e);
            }
            if (value < 1 || value > 4 || !tryAcquire(value)) {
                throw new IllegalStateException("Test fork slot must be free and in 1..4: " + value);
            }
            return value;
        }
        // Module-parallel builds (mvn -T 1C) can start two container executions at once, so the number of
        // fork JVMs may exceed the slot count (e.g. -Dit.forkCount=3 on two modules = 6 JVMs for 4 slots).
        // The surplus forks wait for a slot released by another module's exiting fork instead of failing;
        // only a wait longer than the bound is an error (typically another build holding every slot).
        long waitNanos = TimeUnit.MILLISECONDS.toNanos(SLOT_WAIT_MILLIS);
        long deadline = System.nanoTime() + waitNanos;
        long nextNotice = 0L;
        while (true) {
            for (int slot = 1; slot <= 4; slot++) {
                if (tryAcquire(slot)) return slot;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new IllegalStateException("All test fork slots 1..4 are still occupied after waiting "
                    + SLOT_WAIT_MILLIS + " ms; wait for the other build or raise -Dit.slotWaitMillis");
            }
            // Notice once on entering the wait, then at a low cadence: polling every 500 ms must not flood the build log
            if (System.nanoTime() >= nextNotice) {
                System.err.println("All 4 test fork slots are occupied; waiting up to "
                    + TimeUnit.NANOSECONDS.toSeconds(remaining) + "s for a free slot (-Dit.slotWaitMillis to tune)...");
                nextNotice = System.nanoTime() + TimeUnit.SECONDS.toNanos(NOTICE_INTERVAL_SECONDS);
            }
            try {
                Thread.sleep(Math.min(POLL_MILLIS, TimeUnit.NANOSECONDS.toMillis(remaining)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for a test fork slot", e);
            }
        }
    }

    private static boolean tryAcquire(int slot) {
        Path directory = Path.of(System.getProperty("user.home"), ".accessmesh");
        try {
            Files.createDirectories(directory);
            FileChannel candidate = FileChannel.open(directory.resolve("it-slot-" + slot + ".lck"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.READ);
            try {
                FileLock acquired = candidate.tryLock();
                if (acquired != null) {
                    channel = candidate;
                    lock = acquired;
                    return true;
                }
            } catch (IOException | RuntimeException e) {
                candidate.close();
                throw e;
            }
            candidate.close();
            return false;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot acquire test fork slot " + slot, e);
        }
    }
}
