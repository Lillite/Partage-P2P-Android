package org.dkf.jed2k.pool;

import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.slf4j.Logger;

import java.util.LinkedList;

/**
 * Created by apavlov on 06.03.17.
 */
public abstract class Pool<T> {
    private static final Logger log = org.slf4j.LoggerFactory.getLogger(Pool.class);
    private int maxBuffersCount = 0;
    private int allocatedBuffersCount = 0;
    private int maxAllocatedCount = 0;
    /** The limit asked for: maxBuffersCount is lower after the memory ran out (VT-E4). */
    private int wantedBuffersCount = 0;
    /** No new buffer is created before this time; the ones that come back are used meanwhile. */
    private long createAfter = 0;
    private long nextGrowth = 0;
    /** Never fewer than this: a transfer must go on, however slowly. */
    public static final int MIN_BUFFERS = 4;
    static final long RETRY_AFTER = 1000;
    static final long GROW_EVERY = 30_000;
    LinkedList<T> freeBuffers = new LinkedList<>();
    LinkedList<Long> bufferReleaseTimes = new LinkedList<Long>();


    public Pool(int maxBuffers) {
        assert(maxBuffers > 0);
        maxBuffersCount = maxBuffers;
        wantedBuffersCount = maxBuffers;
    }

    /** A buffer can be had now: one that came back, or a new one. */
    public boolean available(long now) {
        return !freeBuffers.isEmpty() || (allocatedBuffersCount < maxBuffersCount && now >= createAfter);
    }

    /** How many could be had now. */
    public int availableCount(long now) {
        return now >= createAfter ? Math.max(0, maxBuffersCount - allocatedBuffersCount) : freeBuffers.size();
    }

    /** VT-E4: the memory ran out. The limit becomes what it could hold, and grows back little by little. */
    public void outOfMemory(long now) {
        maxBuffersCount = Math.min(maxBuffersCount, Math.max(MIN_BUFFERS, allocatedBuffersCount + freeBuffers.size()));
        createAfter = now + RETRY_AFTER;
        nextGrowth = now + GROW_EVERY;
    }

    protected abstract T createObject() throws JED2KException ;

    public T allocate() throws JED2KException {
        T b = freeBuffers.poll();
        bufferReleaseTimes.poll();
        assert(freeBuffers.size() == bufferReleaseTimes.size());

        if (b == null && allocatedBuffersCount < maxBuffersCount) {
            b = createObject();
        }

        if (b != null) {
            allocatedBuffersCount++;
            maxAllocatedCount = Math.max(maxAllocatedCount, allocatedBuffersCount);
        } else {
            log.warn("Pool allocate no memory, allocated buffers count {} max buffers {}"
                    , allocatedBuffersCount
                    , maxAllocatedCount);
            throw new JED2KException(ErrorCode.NO_MEMORY);
        }

        return b;
    }

    /**
     * reduce allocations counter and move free buffer to cache if max buffers limit greater
     * than count of current allocated buffers and cache dataSize
     * @param b - byte buffer
     * @param sessionTime - current session time when byte buffer has been released
     */
    public void deallocate(T b, long sessionTime) {
        assert(b != null);
        assert(freeBuffers.size() == bufferReleaseTimes.size());
        allocatedBuffersCount--;
        // add free buffer to cache only if limit not exceeded
        if (maxBuffersCount > allocatedBuffersCount + getCachedBuffersCount()) {
            freeBuffers.addFirst(b);
            bufferReleaseTimes.addFirst(sessionTime);
        }
    }

    public int getCachedBuffersCount() {
        return freeBuffers.size();
    }

    int reduceCache(int cacheSize) {
        if (cacheSize == 0) {
            freeBuffers.clear();
            bufferReleaseTimes.clear();
        } else {
            while(freeBuffers.size() > cacheSize) {
                freeBuffers.removeFirst();
                bufferReleaseTimes.removeFirst();
            }
        }

        return freeBuffers.size();
    }

    public void secondTick(long currentSessionTime) {
        // memory may be free again: a little more is tried every 30 s, up to what was asked for
        if (maxBuffersCount < wantedBuffersCount && currentSessionTime >= nextGrowth) {
            maxBuffersCount = Math.min(wantedBuffersCount, maxBuffersCount + Math.max(1, maxBuffersCount / 8));
            nextGrowth = currentSessionTime + GROW_EVERY;
        }
    }

    /**
     * set max buffer count in buffer pool. if new limit greater than previous it is simply increase hi border.
     * if new limit less than previous this call will try to reduce cache to satisfy new border
     * @param maxBuffers new buffers count available for allocation in this buffer pool
     */
    public void setMaxBuffersCount(int maxBuffers) {
        assert(maxBuffers > 0);
        if (maxBuffers < maxBuffersCount) {
            // ok, max buffers count less than previous, try to reduce cache
            int newCacheSize = Math.max(getCachedBuffersCount() - (maxBuffersCount - maxBuffers), 0);
            reduceCache(newCacheSize);
        }

        maxBuffersCount = maxBuffers;
        wantedBuffersCount = maxBuffers;
    }

    @Override
    public String toString() {
        return "buffer pool max{" + maxBuffersCount + "} allocated/maxallocated {" + allocatedBuffersCount + "/" + maxAllocatedCount + "} free {" + freeBuffers.size() + "}";
    }

    public int getMaxBuffersCount() {
        return this.maxBuffersCount;
    }

    public int getAllocatedBuffersCount() {
        return this.allocatedBuffersCount;
    }

    public int getMaxAllocatedCount() {
        return this.maxAllocatedCount;
    }

    public LinkedList<T> getFreeBuffers() {
        return this.freeBuffers;
    }

    public LinkedList<Long> getBufferReleaseTimes() {
        return this.bufferReleaseTimes;
    }
}
