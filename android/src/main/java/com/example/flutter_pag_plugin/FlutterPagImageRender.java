package com.example.flutter_pag_plugin;

import android.graphics.Bitmap;
import android.util.Log;

import org.libpag.PAGComposition;
import org.libpag.PAGDecoder;
import org.libpag.PAGLayer;
import org.libpag.PAGPlayer;

import java.lang.reflect.Field;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;

/**
 * 基于 libpag PAGDecoder 的纯内存渲染器，不依赖 Flutter SurfaceProducer / EGL Surface。
 *
 * 每个 widget 实例只持有一块 per-widget 的 {@link #directBuffer}（接收当前帧的 RGBA），
 * 真正昂贵的 PAGDecoder + Bitmap + frameCache 全部下沉到 {@link SharedEntry}，按
 * cacheKey 进程内复用 + 引用计数 + 自动回收。这样同一资源在同屏出现 N 次时，
 * 只解码 1 次、缓存 1 份，能把 grid/list 等高频复用场景的 native heap 占用从 O(N)
 * 降到 O(1)。
 */
public class FlutterPagImageRender {

    private static final String TAG = "FlutterPagImageRender";

    /** 单个 SharedEntry 的 frameCache 字节上限，超过则自动关闭 cache 走按需解码。 */
    public static final int DEFAULT_MAX_CACHE_BYTES = 8 * 1024 * 1024;

    /** 全局共享条目：以 cacheKey 索引，多个 widget 复用同一份 decoder/cache。 */
    private static final HashMap<String, SharedEntry> sharedEntries = new HashMap<>();

    /** per-widget 状态。 */
    private final SharedEntry entry;
    private final ByteBuffer directBuffer;
    private final long bufferAddress;
    private volatile boolean released = false;

    /**
     * 创建/获取一个 image render。
     *
     * @param cacheKey       null 表示该资源不参与全局共享（bytes 等无法稳定标识的源）
     * @param composition    已加载好的 PAGComposition；如果命中 sharedEntries 会被忽略
     * @param maxFrameRate   <=0 表示使用 composition 自身帧率
     * @param targetWidth    希望渲染的目标像素宽度，<=0 表示不缩放
     * @param targetHeight   希望渲染的目标像素高度，<=0 表示不缩放
     * @param cacheAllFrames true 时启用 lazy 帧缓存（受 DEFAULT_MAX_CACHE_BYTES 约束）
     */
    public static FlutterPagImageRender create(String cacheKey,
                                               PAGComposition composition,
                                               float maxFrameRate,
                                               int targetWidth,
                                               int targetHeight,
                                               boolean cacheAllFrames) {
        if (composition == null) return null;
        SharedEntry e = acquireEntry(cacheKey, composition, maxFrameRate, targetWidth,
                targetHeight, cacheAllFrames);
        if (e == null) return null;
        try {
            int byteLen = e.width * e.height * 4;
            ByteBuffer buf = ByteBuffer.allocateDirect(byteLen).order(ByteOrder.nativeOrder());
            long addr = getDirectBufferAddress(buf);
            if (addr == 0L) {
                Log.w(TAG, "getDirectBufferAddress returned 0, ffi path unavailable");
                releaseEntry(e);
                return null;
            }
            return new FlutterPagImageRender(e, buf, addr);
        } catch (Throwable t) {
            Log.e(TAG, "create render failed", t);
            releaseEntry(e);
            return null;
        }
    }

    private FlutterPagImageRender(SharedEntry entry, ByteBuffer buffer, long bufferAddress) {
        this.entry = entry;
        this.directBuffer = buffer;
        this.bufferAddress = bufferAddress;
    }

    public int width() {
        return entry.width;
    }

    public int height() {
        return entry.height;
    }

    public int numFrames() {
        return entry.numFrames;
    }

    public float frameRate() {
        return entry.frameRate;
    }

    public long duration() {
        return entry.duration;
    }

    public long bufferAddress() {
        return bufferAddress;
    }

    public int bufferLength() {
        return entry.width * entry.height * 4;
    }

    public boolean isReleased() {
        return released;
    }

    /** 把指定帧渲染（或从共享 cache 读出）到当前 widget 的 directBuffer。 */
    public boolean readFrameInto(int frameIndex) {
        if (released) return false;
        return entry.readInto(frameIndex, directBuffer);
    }

    public String[] layerNamesUnderPoint(float x, float y) {
        if (released) return new String[0];
        return entry.layerNamesUnderPoint(x, y);
    }

    public void release() {
        if (released) return;
        released = true;
        releaseEntry(entry);
        // directBuffer 让 GC 回收，DirectByteBuffer 被回收时 native 内存自动释放
    }

    // ============================ SharedEntry 全局缓存 ============================

    private static SharedEntry acquireEntry(String cacheKey,
                                            PAGComposition composition,
                                            float maxFrameRate,
                                            int targetWidth,
                                            int targetHeight,
                                            boolean cacheAllFrames) {
        if (cacheKey != null) {
            synchronized (sharedEntries) {
                SharedEntry hit = sharedEntries.get(cacheKey);
                if (hit != null && !hit.released) {
                    hit.refCount++;
                    return hit;
                }
            }
        }

        SharedEntry created = SharedEntry.build(composition, maxFrameRate, targetWidth,
                targetHeight, cacheAllFrames);
        if (created == null) return null;

        if (cacheKey == null) {
            created.refCount = 1;
            return created;
        }

        synchronized (sharedEntries) {
            SharedEntry hit = sharedEntries.get(cacheKey);
            if (hit != null && !hit.released) {
                // 并发 init 时另一个线程先建好了，丢弃我们这一份
                created.disposeNow();
                hit.refCount++;
                return hit;
            }
            created.cacheKey = cacheKey;
            created.refCount = 1;
            sharedEntries.put(cacheKey, created);
            return created;
        }
    }

    private static void releaseEntry(SharedEntry e) {
        if (e == null) return;
        boolean shouldDispose = false;
        synchronized (sharedEntries) {
            e.refCount--;
            if (e.refCount <= 0) {
                if (e.cacheKey != null) {
                    sharedEntries.remove(e.cacheKey);
                }
                shouldDispose = true;
            }
        }
        if (shouldDispose) e.disposeNow();
    }

    private static float computeRenderScale(int pagW, int pagH, int targetW, int targetH) {
        if (pagW <= 0 || pagH <= 0 || targetW <= 0 || targetH <= 0) return 1.0f;
        float sx = (float) targetW / pagW;
        float sy = (float) targetH / pagH;
        float s = Math.max(sx, sy);
        if (s > 1.0f) s = 1.0f;
        if (s < 0.05f) s = 0.05f;
        return s;
    }

    /**
     * 全局共享的解码 + 缓存条目。由 {@link FlutterPagImageRender} 通过引用计数复用，
     * 多个 widget 共享同一份 decoder/bitmap/frameCache，最后一个 widget 释放时整体清理。
     */
    static final class SharedEntry {
        final PAGComposition composition;
        final int width;
        final int height;
        final int numFrames;
        final float frameRate;
        final long duration;
        final boolean cacheEnabled;
        final Object lock = new Object();

        String cacheKey;
        int refCount = 0;
        PAGDecoder decoder;
        Bitmap bitmap;
        byte[][] frameCache;
        int cachedFrameCount = 0;
        volatile boolean released = false;

        private SharedEntry(PAGComposition composition,
                            PAGDecoder decoder,
                            Bitmap bitmap,
                            int width, int height, int numFrames,
                            float frameRate, long duration,
                            boolean cacheEnabled) {
            this.composition = composition;
            this.decoder = decoder;
            this.bitmap = bitmap;
            this.width = width;
            this.height = height;
            this.numFrames = numFrames;
            this.frameRate = frameRate;
            this.duration = duration;
            this.cacheEnabled = cacheEnabled;
        }

        static SharedEntry build(PAGComposition composition,
                                 float maxFrameRate,
                                 int targetWidth,
                                 int targetHeight,
                                 boolean cacheAllFrames) {
            PAGDecoder decoder = null;
            Bitmap bitmap = null;
            try {
                float scale = computeRenderScale(composition.width(), composition.height(),
                        targetWidth, targetHeight);
                float fr = maxFrameRate > 0 ? maxFrameRate :
                        Math.max(composition.frameRate(), 1f);
                if (scale != 1.0f || maxFrameRate > 0) {
                    decoder = PAGDecoder.Make(composition, fr, scale);
                } else {
                    decoder = PAGDecoder.Make(composition);
                }
                if (decoder == null) return null;

                int w = decoder.width();
                int h = decoder.height();
                int frames = decoder.numFrames();
                if (w <= 0 || h <= 0 || frames <= 0) {
                    decoder.release();
                    return null;
                }
                bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);

                boolean effectiveCache = cacheAllFrames;
                if (effectiveCache) {
                    long estimate = (long) w * h * 4 * frames;
                    if (estimate > DEFAULT_MAX_CACHE_BYTES) {
                        Log.w(TAG, "frame cache estimate " + estimate +
                                "B exceeds limit, fallback to on-demand decode");
                        effectiveCache = false;
                    }
                }

                return new SharedEntry(composition, decoder, bitmap,
                        w, h, frames, decoder.frameRate(), composition.duration(),
                        effectiveCache);
            } catch (Throwable t) {
                Log.e(TAG, "SharedEntry.build failed", t);
                try {
                    if (decoder != null) decoder.release();
                } catch (Throwable ignored) {
                }
                if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
                return null;
            }
        }

        boolean readInto(int frameIndex, ByteBuffer target) {
            if (numFrames <= 0) return false;
            int idx = ((frameIndex % numFrames) + numFrames) % numFrames;
            synchronized (lock) {
                if (released) return false;
                try {
                    if (cacheEnabled) {
                        if (frameCache == null) frameCache = new byte[numFrames][];
                        byte[] hit = frameCache[idx];
                        if (hit != null) {
                            target.rewind();
                            target.put(hit);
                            target.rewind();
                            return true;
                        }
                    }
                    if (decoder == null || !decoder.copyFrameTo(bitmap, idx)) return false;
                    target.rewind();
                    bitmap.copyPixelsToBuffer(target);
                    target.rewind();
                    if (cacheEnabled) {
                        int len = target.capacity();
                        byte[] frame = new byte[len];
                        target.get(frame);
                        target.rewind();
                        frameCache[idx] = frame;
                        cachedFrameCount++;
                        if (cachedFrameCount >= numFrames) {
                            releaseDecoderOnly();
                        }
                    }
                    return true;
                } catch (Throwable t) {
                    Log.w(TAG, "readInto error", t);
                    return false;
                }
            }
        }

        String[] layerNamesUnderPoint(float x, float y) {
            synchronized (lock) {
                if (released || composition == null) return new String[0];
                try {
                    PAGPlayer player = new PAGPlayer();
                    player.setComposition(composition);
                    PAGLayer[] layers = player.getLayersUnderPoint(x, y);
                    player.release();
                    if (layers == null) return new String[0];
                    String[] names = new String[layers.length];
                    for (int i = 0; i < layers.length; i++) {
                        names[i] = layers[i].layerName();
                    }
                    return names;
                } catch (Throwable t) {
                    Log.w(TAG, "layerNamesUnderPoint failed", t);
                    return new String[0];
                }
            }
        }

        private void releaseDecoderOnly() {
            try {
                if (decoder != null) {
                    decoder.release();
                    decoder = null;
                }
            } catch (Throwable ignored) {
            }
            try {
                if (bitmap != null && !bitmap.isRecycled()) {
                    bitmap.recycle();
                    bitmap = null;
                }
            } catch (Throwable ignored) {
            }
        }

        void disposeNow() {
            synchronized (lock) {
                if (released) return;
                released = true;
                try {
                    if (decoder != null) {
                        decoder.release();
                        decoder = null;
                    }
                } catch (Throwable ignored) {
                }
                try {
                    if (bitmap != null && !bitmap.isRecycled()) {
                        bitmap.recycle();
                        bitmap = null;
                    }
                } catch (Throwable ignored) {
                }
                frameCache = null;
                cachedFrameCount = 0;
            }
        }
    }

    // 反射拿 java.nio.Buffer 的 native 内存地址。Android 上 Buffer.address 是
    // package-private long 字段，不在隐藏 API 灰名单内，可稳定访问。
    private static long getDirectBufferAddress(ByteBuffer buffer) {
        try {
            Field f = Buffer.class.getDeclaredField("address");
            f.setAccessible(true);
            return f.getLong(buffer);
        } catch (Throwable t) {
            Log.w(TAG, "reflect Buffer.address failed", t);
            return 0L;
        }
    }
}
