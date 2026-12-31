package org.dkf.jed2k.disk;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * How many blocks received out of order may stay in memory until their piece can be hashed,
 * for all the transfers of a session together. They come from the session's buffer pool: without
 * a limit, a few sources far ahead of a slow one took every buffer, and the next source to send a
 * block found none. Past the limit a block is only on disk, and read back when its turn comes.
 */
public final class HeldBlocks {
    private final AtomicInteger held = new AtomicInteger();
    private volatile int max;

    public HeldBlocks(int max) { this.max = Math.max(0, max); }

    /** The memory ran out, or is back: another limit. Blocks already kept stay until they are hashed or given back. */
    public void setMax(int max) { this.max = Math.max(0, max); }

    /** More blocks are kept than the limit allows (it was lowered). */
    public boolean tooMany() { return held.get() > max; }

    /** One more block kept in memory; false when the limit is reached. */
    public boolean take() {
        while (true) {
            int n = held.get();
            if (n >= max) return false;
            if (held.compareAndSet(n, n + 1)) return true;
        }
    }

    public void release(int n) { if (n > 0) held.addAndGet(-n); }

    public int count() { return held.get(); }
}
