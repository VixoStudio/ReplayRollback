package dev.replayrollback.media;

import java.util.LinkedHashMap;
import java.util.Map;

/** Bounded LRU cache of decoded ARGB frames (bounded by frame count and byte budget). */
public final class FrameCache {
    private final LinkedHashMap<Integer, int[]> map = new LinkedHashMap<>(32, 0.75f, true);
    private final int maxFrames;
    private final long maxBytes;
    private long bytes;

    public FrameCache(int maxFrames, long maxBytes) {
        this.maxFrames = Math.max(2, maxFrames);
        this.maxBytes = Math.max(1024L * 1024L, maxBytes);
    }

    public synchronized int[] get(int index) {
        return map.get(index);
    }

    public synchronized boolean contains(int index) {
        return map.containsKey(index);
    }

    public synchronized void put(int index, int[] pixels) {
        if (pixels == null) return;
        int[] old = map.put(index, pixels);
        if (old != null) bytes -= (long) old.length * 4L;
        bytes += (long) pixels.length * 4L;
        while ((map.size() > maxFrames || bytes > maxBytes) && map.size() > 1) {
            Map.Entry<Integer, int[]> eldest = map.entrySet().iterator().next();
            bytes -= (long) eldest.getValue().length * 4L;
            map.remove(eldest.getKey());
        }
    }

    public synchronized void clear() {
        map.clear();
        bytes = 0L;
    }

    public synchronized int size() {
        return map.size();
    }

    public synchronized long bytes() {
        return bytes;
    }

    public int maxFrames() {
        return maxFrames;
    }

    public long maxBytes() {
        return maxBytes;
    }
}
