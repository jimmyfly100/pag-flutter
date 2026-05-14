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

/**
 * 基于 libpag PAGDecoder 的纯内存渲染器，不依赖 Flutter SurfaceProducer / EGL Surface。
 * 每次 {@link #readFrameInto(int)} 把指定帧渲染到一块共享的 DirectByteBuffer，
 * Flutter 侧通过 dart:ffi 直接读取 {@link #bufferAddress()} 指向的字节，完成
 * RGBA -> ui.Image 的解码。
 */
public class FlutterPagImageRender {

    private static final String TAG = "FlutterPagImageRender";

    private final PAGComposition composition;
    private final PAGDecoder decoder;
    private final Bitmap bitmap;
    private final ByteBuffer directBuffer;
    private final long bufferAddress;
    private final int width;
    private final int height;
    private final int numFrames;
    private final float frameRate;
    private final long duration;
    private final boolean cacheAllFrames;
    private byte[][] frameCache;
    private final Object lock = new Object();
    private volatile boolean released = false;

    /**
     * 创建一个 image render。失败时返回 null。
     *
     * @param composition    已加载好的 PAGComposition（通常是 PAGFile）
     * @param maxFrameRate   <=0 表示使用 composition 自身帧率
     * @param cacheAllFrames true 时会在 prepareCache 中一次性把全部帧渲染到内存
     */
    public static FlutterPagImageRender create(PAGComposition composition,
                                               float maxFrameRate,
                                               boolean cacheAllFrames) {
        if (composition == null) return null;
        PAGDecoder decoder = null;
        Bitmap bitmap = null;
        try {
            if (maxFrameRate > 0) {
                decoder = PAGDecoder.Make(composition, maxFrameRate, 1.0f);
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

            int byteLen = w * h * 4;
            ByteBuffer buf = ByteBuffer.allocateDirect(byteLen).order(ByteOrder.nativeOrder());
            long addr = getDirectBufferAddress(buf);
            if (addr == 0L) {
                Log.w(TAG, "getDirectBufferAddress returned 0, ffi path unavailable");
                decoder.release();
                bitmap.recycle();
                return null;
            }
            return new FlutterPagImageRender(composition, decoder, bitmap, buf, addr,
                    w, h, frames, decoder.frameRate(), composition.duration(), cacheAllFrames);
        } catch (Throwable t) {
            Log.e(TAG, "create decoder failed", t);
            try {
                if (decoder != null) decoder.release();
            } catch (Throwable ignored) {
            }
            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            return null;
        }
    }

    private FlutterPagImageRender(PAGComposition composition,
                                  PAGDecoder decoder,
                                  Bitmap bitmap,
                                  ByteBuffer buffer,
                                  long bufferAddress,
                                  int width,
                                  int height,
                                  int numFrames,
                                  float frameRate,
                                  long duration,
                                  boolean cacheAllFrames) {
        this.composition = composition;
        this.decoder = decoder;
        this.bitmap = bitmap;
        this.directBuffer = buffer;
        this.bufferAddress = bufferAddress;
        this.width = width;
        this.height = height;
        this.numFrames = numFrames;
        this.frameRate = frameRate;
        this.duration = duration;
        this.cacheAllFrames = cacheAllFrames;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int numFrames() {
        return numFrames;
    }

    public float frameRate() {
        return frameRate;
    }

    public long duration() {
        return duration;
    }

    public long bufferAddress() {
        return bufferAddress;
    }

    public int bufferLength() {
        return width * height * 4;
    }

    public boolean isReleased() {
        return released;
    }

    /**
     * 如果开启了 cacheAllFramesInMemory，则提前一次性把所有帧渲染到 byte[][]，
     * 后续 readFrameInto 直接做内存拷贝，避免重复解码。
     */
    public void prepareCache() {
        if (!cacheAllFrames) return;
        synchronized (lock) {
            if (released || frameCache != null) return;
            byte[][] cache = new byte[numFrames][];
            int len = bufferLength();
            for (int i = 0; i < numFrames; i++) {
                if (released) return;
                try {
                    if (!decoder.copyFrameTo(bitmap, i)) {
                        Log.w(TAG, "copyFrameTo failed for index " + i);
                        continue;
                    }
                    directBuffer.rewind();
                    bitmap.copyPixelsToBuffer(directBuffer);
                    directBuffer.rewind();
                    byte[] frame = new byte[len];
                    directBuffer.get(frame);
                    cache[i] = frame;
                } catch (Throwable t) {
                    Log.w(TAG, "prepareCache index=" + i + " failed", t);
                }
            }
            frameCache = cache;
        }
    }

    /**
     * 把指定帧渲染到共享 buffer。frameIndex 会做取模归一化。
     */
    public boolean readFrameInto(int frameIndex) {
        if (numFrames <= 0) return false;
        int idx = ((frameIndex % numFrames) + numFrames) % numFrames;
        synchronized (lock) {
            if (released) return false;
            try {
                if (cacheAllFrames && frameCache != null && frameCache[idx] != null) {
                    directBuffer.rewind();
                    directBuffer.put(frameCache[idx]);
                    directBuffer.rewind();
                    return true;
                }
                if (!decoder.copyFrameTo(bitmap, idx)) return false;
                directBuffer.rewind();
                bitmap.copyPixelsToBuffer(directBuffer);
                directBuffer.rewind();
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "readFrameInto error", t);
                return false;
            }
        }
    }

    public String[] layerNamesUnderPoint(float x, float y) {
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

    public void release() {
        synchronized (lock) {
            if (released) return;
            released = true;
            try {
                decoder.release();
            } catch (Throwable ignored) {
            }
            try {
                if (!bitmap.isRecycled()) bitmap.recycle();
            } catch (Throwable ignored) {
            }
            frameCache = null;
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
