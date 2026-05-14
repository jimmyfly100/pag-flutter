package com.example.flutter_pag_plugin;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.libpag.PAGFile;
import org.libpag.PAGLayer;
import org.libpag.PAGSurface;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import io.flutter.embedding.engine.plugins.FlutterPlugin;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;
import io.flutter.plugin.common.MethodChannel.MethodCallHandler;
import io.flutter.plugin.common.MethodChannel.Result;
import io.flutter.view.TextureRegistry;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;

/**
 * FlutterPagPlugin
 */
public class FlutterPagPlugin implements FlutterPlugin, MethodCallHandler {
    /// The MethodChannel that will the communication between Flutter and native Android
    ///
    /// This local reference serves to register the plugin with the Flutter Engine and unregister it
    /// when the Flutter Engine is detached from the Activity
    private MethodChannel channel;
    TextureRegistry textureRegistry;
    Context context;
//    io.flutter.plugin.common.PluginRegistry.Registrar registrar;
    FlutterPlugin.FlutterAssets flutterAssets;
    private Handler handler = new Handler(Looper.getMainLooper());

    // 多引擎使用是plugin的集合，请留意该场景下需手动释放，否则存在内存泄漏的问题
    public static List<FlutterPagPlugin> pluginList = new ArrayList<FlutterPagPlugin>();

    private final HashMap<String, FlutterPagPlayer> layerMap = new HashMap<String, FlutterPagPlayer>();
    private final HashMap<String, TextureRegistry.SurfaceProducer> entryMap = new HashMap<>();
    //用于记录当前缓存可用的entry id
    private final LinkedList<String>  freeEntryPool = new LinkedList<>();
    //由于进入缓存池之前的entry清理是异步的，先放入此pool以避免超过缓存上限
    private final LinkedList<String>  preFreeEntryPool = new LinkedList<>();
    private final HashMap<String, ReuseItem> reuseMap = new HashMap<>();
    private final HashMap<String, List<Result>> resultMap = new HashMap<>();

    // PAGImageView 模式（不依赖 SurfaceProducer）相关状态
    private final HashMap<Integer, FlutterPagImageRender> imageRenderMap = new HashMap<>();
    private final AtomicInteger imageRenderIdGen = new AtomicInteger(1);

    // 原生接口
    final static String _nativeInit = "initPag";
    final static String _nativeRelease = "release";
    final static String _nativeStart = "start";
    final static String _nativeStop = "stop";
    final static String _nativePause = "pause";
    final static String _nativeSetProgress = "setProgress";
    final static String _nativeGetPointLayer = "getLayersUnderPoint";
    final static String _nativeEnableCache = "enableCache";
    final static String _nativeSetCacheSize = "setCacheSize";
    final static String _nativeEnableMultiThread = "enableMultiThread";
    final static String _nativeEnableReuse = "enableReuse";

    // PAGImageView 走的方法名（与原 surface 模式接口完全隔离）
    final static String _nativeImageViewInit = "imageView.init";
    final static String _nativeImageViewFlush = "imageView.flush";
    final static String _nativeImageViewRelease = "imageView.release";
    final static String _nativeImageViewGetPointLayer = "imageView.getLayersUnderPoint";


    // 参数
    final static String _argumentTextureId = "textureId";
    final static String _argumentAssetName = "assetName";
    final static String _argumentPackage = "package";
    final static String _argumentUrl = "url";
    final static String _argumentBytes = "bytesData";
    final static String _argumentRepeatCount = "repeatCount";
    final static String _argumentInitProgress = "initProgress";
    final static String _argumentAutoPlay = "autoPlay";
    final static String _argumentWidth = "width";
    final static String _argumentHeight = "height";
    final static String _argumentPointX = "x";
    final static String _argumentPointY = "y";
    final static String _argumentProgress = "progress";
    final static String _argumentEvent = "PAGEvent";
    final static String _argumentCacheEnabled = "cacheEnabled";
    final static String _argumentCacheSize = "cacheSize";
    final static String _argumentMultiThreadEnabled = "multiThreadEnabled";
    final static String _argumentReuse = "reuse";
    final static String _argumentReuseKey = "reuseKey";
    final static String _argumentViewId = "viewId";
    final static String _argumentReuseEnabled = "reuseEnabled";
    final static String _argumentFrameAvailable = "frameAvailable";

    // PAGImageView 相关参数
    final static String _argumentRenderId = "renderId";
    final static String _argumentFrameIndex = "frameIndex";
    final static String _argumentCacheAllFrames = "cacheAllFrames";
    final static String _argumentMaxFrameRate = "maxFrameRate";
    final static String _argumentTargetWidth = "targetWidth";
    final static String _argumentTargetHeight = "targetHeight";
    final static String _argumentBufferAddress = "bufferAddress";
    final static String _argumentBufferLength = "bufferLength";
    final static String _argumentFrameCount = "frameCount";
    final static String _argumentFrameRate = "frameRate";
    final static String _argumentDuration = "duration";

    // 回调
    final static String _playCallback = "PAGCallback";
    final static String _eventStart = "onAnimationStart";
    final static String _eventEnd = "onAnimationEnd";
    final static String _eventCancel = "onAnimationCancel";
    final static String _eventRepeat = "onAnimationRepeat";
    final static String _eventUpdate = "onAnimationUpdate";
    final static String _eventFrameReady = "onFrameReady";

    private volatile boolean isEngineAttached = false;

    private boolean useCache = false;  // 高版本flutter复用容器不稳定，关闭
    private int maxFreePoolSize = 10;
    private boolean reuseEnabled = false;  //flutter3.16有渲染bug，无法启用，且暂时与frameReady策略冲突

    public FlutterPagPlugin() {
    }

//    public FlutterPagPlugin(io.flutter.plugin.common.PluginRegistry.Registrar registrar) {
//        pluginList.add(this);
//        this.registrar = registrar;
//        textureRegistry = registrar.textures();
//        context = registrar.context();
//        DataLoadHelper.INSTANCE.initDiskCache(context, DataLoadHelper.INSTANCE.DEFAULT_DIS_SIZE);
//    }

    @Override
    public void onAttachedToEngine(@NonNull FlutterPluginBinding binding) {
        isEngineAttached = true;
        if (!pluginList.contains(this)) {
            pluginList.add(this);
        }
        flutterAssets = binding.getFlutterAssets();
        channel = new MethodChannel(binding.getBinaryMessenger(), "flutter_pag_plugin");
        channel.setMethodCallHandler(this);
        context = binding.getApplicationContext();
        textureRegistry = binding.getTextureRegistry();
        DataLoadHelper.INSTANCE.initDiskCache(context, DataLoadHelper.INSTANCE.DEFAULT_DIS_SIZE);
    }

//    public static void registerWith(io.flutter.plugin.common.PluginRegistry.Registrar registrar) {
//        final FlutterPagPlugin plugin = new FlutterPagPlugin(registrar);
//        registrar.addViewDestroyListener(new PluginRegistry.ViewDestroyListener() {
//            @Override
//            public boolean onViewDestroy(FlutterNativeView flutterNativeView) {
//                plugin.onDestroy();
//                pluginList.remove(this);
//                return false; // We are not interested in assuming ownership of the NativeView.
//            }
//        });
//    }

    @Override
    public void onMethodCall(@NonNull MethodCall call, @NonNull Result result) {
        switch (call.method) {
            case _nativeInit:
                initPag(call, result);
                break;
            case _nativeStart:
                start(call);
                result.success("");
                break;
            case _nativeStop:
                stop(call);
                result.success("");
                break;
            case _nativePause:
                pause(call);
                result.success("");
                break;
            case _nativeSetProgress:
                setProgress(call);
                result.success("");
                break;
            case _nativeRelease:
                release(call);
                result.success("");
                break;
            case _nativeGetPointLayer:
                result.success(getLayersUnderPoint(call));
                break;
            case _nativeEnableCache:
                enableCache(call);
                result.success("");
                break;
            case _nativeSetCacheSize:
                setCacheSize(call);
                result.success("");
                break;
            case _nativeEnableMultiThread:
                enableMultiThread(call);
                result.success("");
                break;
            case _nativeEnableReuse:
                enableReuse(call);
                result.success("");
                break;
            case _nativeImageViewInit:
                initImageView(call, result);
                break;
            case _nativeImageViewFlush:
                flushImageView(call, result);
                break;
            case _nativeImageViewRelease:
                releaseImageView(call);
                result.success("");
                break;
            case _nativeImageViewGetPointLayer:
                result.success(getImageViewLayersUnderPoint(call));
                break;
            default:
                result.notImplemented();
                break;
        }
    }

    private void enableCache(final MethodCall call) {
        useCache = call.argument(_argumentCacheEnabled);
    }

    private void setCacheSize(final MethodCall call) {
        maxFreePoolSize = call.argument(_argumentCacheSize);
    }

    private void enableMultiThread(final MethodCall call) {
        WorkThreadExecutor.getInstance().enableMultiThread(call.argument(_argumentMultiThreadEnabled));
    }

    private void enableReuse(final MethodCall call) {
        reuseEnabled = call.argument(_argumentReuseEnabled);
    }


    private void initPag(final MethodCall call, final Result result) {
        String assetName = call.argument(_argumentAssetName);
        byte[] bytes = call.argument(_argumentBytes);
        String url = call.argument(_argumentUrl);
        String flutterPackage = call.argument(_argumentPackage);
        boolean reuse = call.argument(_argumentReuse);
        String reuseKey = call.argument(_argumentReuseKey);
        int viewId = call.argument(_argumentViewId);

        if (reuseEnabled && reuse && reuseKey != null && !reuseKey.isEmpty()) {
            ReuseItem reuseItem = reuseMap.get(reuseKey);
            if (reuseItem != null && reuseItem.init) {
                //如果拿到了初始化完成的reuseItem，直接返回结果
                reuseItem.usingViewSet.add(viewId);
                final HashMap<String, Object> callback = new HashMap<String, Object>();
                callback.put(_argumentTextureId, reuseItem.textureId);
                callback.put(_argumentWidth, (double) reuseItem.width);
                callback.put(_argumentHeight, (double) reuseItem.height);
                result.success(callback);
                return;
            } else if (reuseItem != null){
                reuseItem.usingViewSet.add(viewId);
                List<Result> list = resultMap.get(reuseKey);
                if (list == null) {
                    list = new LinkedList<>();
                    resultMap.put(reuseKey, list);
                }
                list.add(result);
                return;
            } else {
                //此处需往reuseMap里预先放入item以防止异步情境下不能正确走到复用
                ReuseItem tempItem = new ReuseItem();
                tempItem.usingViewSet.add(viewId);
                reuseMap.put(reuseKey, tempItem);
            }
        }

        if (bytes != null) {
            initPagPlayerAndCallback(PAGFile.Load(bytes), call, result);
        } else if (assetName != null) {
            String assetKey;
            if (flutterAssets != null) {
                if (flutterPackage == null || flutterPackage.isEmpty()) {
                    assetKey = flutterAssets.getAssetFilePathByName(assetName);
                } else {
                    assetKey = flutterAssets.getAssetFilePathByName(assetName, flutterPackage);
                }
            } else {
                assetKey = "";
            }

            if (assetKey == null) {
                error(call, result, "-1100", "asset资源加载错误: " + assetName, null);
                return;
            }
            WorkThreadExecutor.getInstance().post(() -> {
                PAGFile composition = PAGFile.Load(context.getAssets(), assetKey);
                handler.post(() -> {
                    if (!isEngineAttached) return;
                    initPagPlayerAndCallback(composition, call, result);
                });
            });
        } else if (url != null) {
            DataLoadHelper.INSTANCE.loadPag(url, new Function1<byte[], Unit>() {
                @Override
                public Unit invoke(final byte[] bytes) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!isEngineAttached) return;
                            if (bytes == null) {
                                error(call, result, "-1100", "url资源加载错误: " + url, null);
                                return;
                            }

                            initPagPlayerAndCallback(PAGFile.Load(bytes), call, result);
                        }
                    });

                    return null;
                }
            }, DataLoadHelper.FROM_PLUGIN);
        } else {
            error(call, result, "-1100", "未添加资源", null);
        }
    }

    private void initPagPlayerAndCallback(PAGFile composition, MethodCall call, final Result result) {
        if (!isEngineAttached) {
            Log.w("FlutterPagPlugin", "Engine already detached, skip initPagPlayerAndCallback");
            return;
        }
        if (composition == null) {
            error(call, result, "-1100", "load composition is null! " + call.argument(_argumentAssetName), null);
            return;
        }


        final int repeatCount = call.argument(_argumentRepeatCount);
        final double initProgress = call.argument(_argumentInitProgress);
        final boolean autoPlay = call.argument(_argumentAutoPlay);

        final boolean reuse = call.argument(_argumentReuse);
        final String reuseKey = call.argument(_argumentReuseKey);
        final int viewId = call.argument(_argumentViewId);
        final FlutterPagPlayer pagPlayer;
        final String currentId;
        final TextureRegistry.SurfaceProducer entry;

        if (freeEntryPool.isEmpty() || !useCache) {
            pagPlayer = new FlutterPagPlayer();
            entry = textureRegistry.createSurfaceProducer();
            currentId = String.valueOf(entry.id());
            entryMap.put(String.valueOf(entry.id()), entry);
            // 关键修复：注册 SurfaceProducer.Callback，处理 surface 生命周期事件。
            // 不注册的话，App 进入后台或低内存场景下 Flutter 会销毁底层 Surface（API28+ 下是 ImageReader 的
            // HardwareBuffer），而 PAGPlayer 仍持有失效的 PAGSurface 继续 flush，导致 Impeller(Vulkan) 在
            // allocator_vk.cc 报 ErrorInitializationFailed，最终在 canvas.cc:1222 触发
            // "Check failed: back_texture" 的 FATAL 崩溃。
            //
            // 这里只重写 Flutter 3.22 开始就存在的旧名 onSurfaceCreated / onSurfaceDestroyed 方法
            //（虽然 3.27/3.28 开始被新名 onSurfaceAvailable/onSurfaceCleanup 取代并标记 forRemoval，
            // 但 Flutter SDK 的默认实现保证了新名调用最终会回落到旧名上，所以兼容性最好）。
            final TextureRegistry.SurfaceProducer producerRef = entry;
            final FlutterPagPlayer playerRef = pagPlayer;
            entry.setCallback(new TextureRegistry.SurfaceProducer.Callback() {
                @SuppressWarnings({"removal", "deprecation"})
                @Override
                public void onSurfaceCreated() {
                    if (playerRef == null || playerRef.isRelease()) return;
                    Surface newSurface = producerRef.getSurface();
                    if (newSurface != null) {
                        playerRef.handleSurfaceAvailable(newSurface);
                    }
                }

                @SuppressWarnings({"removal", "deprecation"})
                @Override
                public void onSurfaceDestroyed() {
                    if (playerRef == null || playerRef.isRelease()) return;
                    playerRef.handleSurfaceLost();
                }
            });
//            SurfaceTexture.OnFrameAvailableListener listener = null;
//            try {
//                Class<?> surfaceTextureClass = entry.getClass();
//                Field handlerField = surfaceTextureClass.getDeclaredField("onFrameListener");
//                handlerField.setAccessible(true);
//                listener = (SurfaceTexture.OnFrameAvailableListener) handlerField.get(entry);
//            } catch (NoSuchFieldException | IllegalAccessException e) {
//                e.printStackTrace();
//            }
//            SurfaceTexture.OnFrameAvailableListener finalH = listener;
//            surfaceTexture.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
//                private boolean isFirstCall = true;
//                @Override
//                public void onFrameAvailable(SurfaceTexture surfaceTexture) {
//                    if (finalH != null) {
//                        finalH.onFrameAvailable(surfaceTexture);
//                    }
//
//                    //该listener会不断回调，给flutter的通信只需要一次，避免冗余调用
//                    if (!isFirstCall) return;
//                    isFirstCall = false;
//                    handler.post(() -> {
//                        notifyFrameReady(entry.id(), viewId);
//                    });
//                }
//            });

            layerMap.put(String.valueOf(entry.id()), pagPlayer);
        } else {
            currentId = freeEntryPool.removeFirst();
            entry = entryMap.get(currentId);
            preFreeEntryPool.remove(currentId);
            pagPlayer = layerMap.get(currentId);
            if (pagPlayer == null) {
                error(call, result, "-1101", "id异常，未命中缓存！", null);
                return;
            }
            if (pagPlayer.isRelease()) {
                error(call, result, "-1102", "PagPlayer异常！", null);
                return;
            }
            notifyFrameReady(Long.parseLong(currentId), viewId);
        }

        if (entry != null) {
            entry.setSize(composition.width(), composition.height());
            Surface surface = entry.getSurface();
            final PAGSurface pagSurface = PAGSurface.FromSurface(surface);
            pagPlayer.setSurface(pagSurface);
        }
        WorkThreadExecutor.getInstance().post(() -> {
            pagPlayer.init(composition, repeatCount, initProgress, channel, Long.parseLong(currentId));
            pagPlayer.updateBufferSize();

            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (!isEngineAttached) return;
                    notifyFrameReady(Long.parseLong(currentId), viewId);
                    if (autoPlay) {
                        pagPlayer.start();
                    }
                    final HashMap<String, Object> callback = new HashMap<String, Object>();
                    callback.put(_argumentTextureId, Long.parseLong(currentId));
                    callback.put(_argumentWidth, (double) composition.width());
                    callback.put(_argumentHeight, (double) composition.height());
                    result.success(callback);
                    if (reuseEnabled && reuse && reuseKey != null && !reuseKey.isEmpty()) {
                        ReuseItem reuseItem = reuseMap.get(reuseKey);
                        if (reuseItem != null) {
                            reuseItem.init(Long.parseLong(currentId), composition.width(), composition.height());
                            List<Result> list = resultMap.get(reuseKey);
                            if (list != null) {
                                for (Result r : list) {
                                    r.success(callback);
                                }
                                list.clear();
                                resultMap.remove(reuseKey);
                            }
                        } else {
                            reuseItem = new ReuseItem(Long.parseLong(currentId), composition.width(), composition.height());
                            reuseItem.usingViewSet.add(viewId);
                            reuseMap.put(reuseKey, reuseItem);
                        }
                    }
                }
            });
        });


    }

    private void notifyFrameReady(long textureId, int viewId) {
        final HashMap<String, Object> arguments = new HashMap<>();
        arguments.put(FlutterPagPlugin._argumentTextureId, textureId);
        arguments.put(FlutterPagPlugin._argumentViewId, viewId);
        arguments.put(FlutterPagPlugin._argumentEvent, _eventFrameReady);
        channel.invokeMethod(FlutterPagPlugin._playCallback, arguments);
    }

    void error(MethodCall call, Result result, @NonNull String errorCode, @Nullable String errorMessage, @Nullable Object errorDetails) {
        result.error(errorCode, errorMessage, errorDetails);
        final boolean reuse = call.argument(_argumentReuse);
        final String reuseKey = call.argument(_argumentReuseKey);
        if (reuseEnabled && reuse && reuseKey != null && !reuseKey.isEmpty()) {
            reuseMap.remove(reuseKey);
            List<Result> list = resultMap.remove(reuseKey);
            if (list != null) {
                for (Result r : list) {
                    r.error(errorCode, errorMessage, errorDetails);
                }
                list.clear();
            }
        }
    }

    void start(MethodCall call) {
        FlutterPagPlayer flutterPagPlayer = getFlutterPagPlayer(call);
        if (flutterPagPlayer != null) {
            flutterPagPlayer.start();
        }
    }

    void stop(MethodCall call) {
        FlutterPagPlayer flutterPagPlayer = getFlutterPagPlayer(call);
        if (flutterPagPlayer != null) {
            flutterPagPlayer.stop();
        }
    }

    void pause(MethodCall call) {
        FlutterPagPlayer flutterPagPlayer = getFlutterPagPlayer(call);
        if (flutterPagPlayer != null) {
            flutterPagPlayer.pause();
        }
    }

    void setProgress(MethodCall call) {
        double progress = call.argument(_argumentProgress);
        FlutterPagPlayer flutterPagPlayer = getFlutterPagPlayer(call);
        if (flutterPagPlayer != null) {
            flutterPagPlayer.setProgressValue(progress);
        }
    }

    void release(MethodCall call) {
        final boolean reuse = call.argument(_argumentReuse);
        final String reuseKey = call.argument(_argumentReuseKey);
        final int viewId = call.argument(_argumentViewId);
        final int textureId = call.argument(_argumentTextureId);
        final boolean frameAvailable = call.argument(_argumentFrameAvailable); //标记surface是否正常，不正常不走缓存


        if (reuseEnabled && reuse && reuseKey != null && !reuseKey.isEmpty()) {
            ReuseItem reuseItem = reuseMap.get(reuseKey);
            if (reuseItem != null && reuseItem.textureId == textureId ) {
                reuseItem.usingViewSet.remove(viewId);
                if (reuseItem.usingViewSet.isEmpty()) {
                    //如果remove后为空，则该texture已经无flutter view使用，走清理

                    reuseMap.remove(reuseKey);
                } else {
                    //当前texture仍有人使用，重用不清理
                    return;
                }
            }
        }

        if (textureId < 0) return;

        if (useCache && preFreeEntryPool.size() < maxFreePoolSize && frameAvailable) {
            FlutterPagPlayer flutterPagPlayer = layerMap.get(getTextureId(call));
            preFreeEntryPool.add(textureId + "");
            if (flutterPagPlayer != null) {
                flutterPagPlayer.cancel();
                WorkThreadExecutor.getInstance().post(() -> {
                    flutterPagPlayer.clear();
                    handler.post(() -> {
                        freeEntryPool.add(textureId + "");
                    });
                });
            }
        } else {
            FlutterPagPlayer flutterPagPlayer = layerMap.remove(getTextureId(call));
            if (flutterPagPlayer != null) {
                flutterPagPlayer.stop();
                flutterPagPlayer.release();
            }

            TextureRegistry.SurfaceProducer entry = entryMap.remove(getTextureId(call));
            if (entry != null) {
                entry.release();
            }
        }
    }

    // ===================== PAGImageView 实现（不走 SurfaceProducer） =====================

    private void initImageView(final MethodCall call, final Result result) {
        final String assetName = call.argument(_argumentAssetName);
        final byte[] bytes = call.argument(_argumentBytes);
        final String url = call.argument(_argumentUrl);
        final String flutterPackage = call.argument(_argumentPackage);
        final boolean cacheAllFrames = Boolean.TRUE.equals(call.argument(_argumentCacheAllFrames));
        final double maxFrameRate = call.argument(_argumentMaxFrameRate) == null ? 0 : ((Number) call.argument(_argumentMaxFrameRate)).doubleValue();
        final int targetWidth = call.argument(_argumentTargetWidth) == null ? 0 : ((Number) call.argument(_argumentTargetWidth)).intValue();
        final int targetHeight = call.argument(_argumentTargetHeight) == null ? 0 : ((Number) call.argument(_argumentTargetHeight)).intValue();

        // 同一资源 + 同一 target 尺寸 + 同一帧率上限 在进程内全局共享 decoder/cache。
        // bytes 数据源不参与共享（无稳定标识），传 null cacheKey 让 render 走独立条目。
        final String cacheKey = buildImageCacheKey(assetName, flutterPackage, url, targetWidth, targetHeight, maxFrameRate);

        if (bytes != null) {
            buildImageRenderAsync(null, PAGFile.Load(bytes), (float) maxFrameRate, targetWidth, targetHeight, cacheAllFrames, call, result);
        } else if (assetName != null) {
            String assetKey;
            if (flutterAssets != null) {
                if (flutterPackage == null || flutterPackage.isEmpty()) {
                    assetKey = flutterAssets.getAssetFilePathByName(assetName);
                } else {
                    assetKey = flutterAssets.getAssetFilePathByName(assetName, flutterPackage);
                }
            } else {
                assetKey = "";
            }
            if (assetKey == null) {
                result.error("-1100", "asset资源加载错误: " + assetName, null);
                return;
            }
            final String finalAssetKey = assetKey;
            WorkThreadExecutor.getInstance().post(() -> {
                final PAGFile composition = PAGFile.Load(context.getAssets(), finalAssetKey);
                handler.post(() -> {
                    if (!isEngineAttached) return;
                    buildImageRenderAsync(cacheKey, composition, (float) maxFrameRate, targetWidth, targetHeight, cacheAllFrames, call, result);
                });
            });
        } else if (url != null) {
            DataLoadHelper.INSTANCE.loadPag(url, new Function1<byte[], Unit>() {
                @Override
                public Unit invoke(final byte[] data) {
                    handler.post(() -> {
                        if (!isEngineAttached) return;
                        if (data == null) {
                            result.error("-1100", "url资源加载错误: " + url, null);
                            return;
                        }
                        buildImageRenderAsync(cacheKey, PAGFile.Load(data), (float) maxFrameRate, targetWidth, targetHeight, cacheAllFrames, call, result);
                    });
                    return null;
                }
            }, DataLoadHelper.FROM_PLUGIN);
        } else {
            result.error("-1100", "未添加资源", null);
        }
    }

    private static String buildImageCacheKey(String assetName, String flutterPackage, String url,
                                             int targetWidth, int targetHeight, double maxFrameRate) {
        if (assetName != null) {
            return "asset|" + (flutterPackage == null ? "" : flutterPackage) + "|" + assetName +
                    "|" + targetWidth + "x" + targetHeight + "|" + maxFrameRate;
        }
        if (url != null) {
            return "url|" + url + "|" + targetWidth + "x" + targetHeight + "|" + maxFrameRate;
        }
        return null;
    }

    private void buildImageRenderAsync(final String cacheKey,
                                       final PAGFile composition,
                                       final float maxFrameRate,
                                       final int targetWidth,
                                       final int targetHeight,
                                       final boolean cacheAllFrames,
                                       final MethodCall call,
                                       final Result result) {
        if (composition == null) {
            result.error("-1100", "load composition is null! " + call.argument(_argumentAssetName), null);
            return;
        }
        WorkThreadExecutor.getInstance().post(() -> {
            final FlutterPagImageRender render = FlutterPagImageRender.create(cacheKey, composition, maxFrameRate, targetWidth, targetHeight, cacheAllFrames);
            if (render == null) {
                handler.post(() -> {
                    if (!isEngineAttached) return;
                    result.error("-1103", "PAGDecoder 初始化失败", null);
                });
                return;
            }
            final int renderId = imageRenderIdGen.getAndIncrement();
            handler.post(() -> {
                if (!isEngineAttached) {
                    render.release();
                    return;
                }
                imageRenderMap.put(renderId, render);
                HashMap<String, Object> ret = new HashMap<>();
                ret.put(_argumentRenderId, renderId);
                ret.put(_argumentWidth, (double) render.width());
                ret.put(_argumentHeight, (double) render.height());
                ret.put(_argumentFrameCount, render.numFrames());
                ret.put(_argumentFrameRate, (double) render.frameRate());
                ret.put(_argumentDuration, render.duration());
                ret.put(_argumentBufferAddress, render.bufferAddress());
                ret.put(_argumentBufferLength, render.bufferLength());
                result.success(ret);
            });
        });
    }

    private void flushImageView(final MethodCall call, final Result result) {
        Integer renderId = call.argument(_argumentRenderId);
        Integer frameIndex = call.argument(_argumentFrameIndex);
        if (renderId == null || frameIndex == null) {
            result.error("-1104", "renderId/frameIndex 缺失", null);
            return;
        }
        final FlutterPagImageRender render = imageRenderMap.get(renderId);
        if (render == null || render.isReleased()) {
            result.error("-1105", "image render 不存在或已释放", null);
            return;
        }
        final int idx = frameIndex;
        WorkThreadExecutor.getInstance().post(() -> {
            final boolean ok = render.readFrameInto(idx);
            handler.post(() -> {
                if (!isEngineAttached) return;
                result.success(ok);
            });
        });
    }

    private void releaseImageView(final MethodCall call) {
        Integer renderId = call.argument(_argumentRenderId);
        if (renderId == null) return;
        final FlutterPagImageRender render = imageRenderMap.remove(renderId);
        if (render == null) return;
        WorkThreadExecutor.getInstance().post(render::release);
    }

    private List<String> getImageViewLayersUnderPoint(MethodCall call) {
        Integer renderId = call.argument(_argumentRenderId);
        List<String> names = new ArrayList<>();
        if (renderId == null) return names;
        FlutterPagImageRender render = imageRenderMap.get(renderId);
        if (render == null) return names;
        Double x = call.argument(_argumentPointX);
        Double y = call.argument(_argumentPointY);
        if (x == null || y == null) return names;
        String[] arr = render.layerNamesUnderPoint(x.floatValue(), y.floatValue());
        for (String name : arr) {
            if (name != null) names.add(name);
        }
        return names;
    }

    // ===================================================================================

    List<String> getLayersUnderPoint(MethodCall call) {
        FlutterPagPlayer flutterPagPlayer = getFlutterPagPlayer(call);

        List<String> layerNames = new ArrayList<>();
        PAGLayer[] layers = null;
        if (flutterPagPlayer != null) {
            layers = flutterPagPlayer.getLayersUnderPoint(
                    ((Double) call.argument(_argumentPointX)).floatValue(), ((Double) call.argument(_argumentPointY)).floatValue());
        }

        if (layers != null) {
            for (PAGLayer layer : layers) {
                layerNames.add(layer.layerName());
            }
        }

        return layerNames;
    }

    FlutterPagPlayer getFlutterPagPlayer(MethodCall call) {
        return layerMap.get(getTextureId(call));
    }

    String getTextureId(MethodCall call) {
        return "" + call.argument(_argumentTextureId);
    }

    //插件销毁
    public void onDestroy() {
        releaseAll();
        channel.setMethodCallHandler(null);
    }

    // 释放全部资源
    public void releaseAll() {
        for (FlutterPagPlayer pagPlayer : layerMap.values()) {
            pagPlayer.release();
        }
        for (TextureRegistry.SurfaceProducer entry : entryMap.values()) {
            entry.release();
        }
        for (FlutterPagImageRender render : imageRenderMap.values()) {
            render.release();
        }
        freeEntryPool.clear();
        preFreeEntryPool.clear();
        reuseMap.clear();
        resultMap.clear();
        layerMap.clear();
        entryMap.clear();
        imageRenderMap.clear();
    }

    @Override
    public void onDetachedFromEngine(@NonNull FlutterPluginBinding binding) {
        isEngineAttached = false;
        onDestroy();
    }

    public static class ReuseItem {
        public long textureId = -1;
        public Set<Integer> usingViewSet = new HashSet<>();
        public int width = 0;
        public int height = 0;
        public boolean init = false;

        public ReuseItem(long textureId, int width, int height) {
            this.textureId = textureId;
            this.width = width;
            this.height = height;
            init = true;
        }

        public ReuseItem(){}

        public void init(long textureId, int width, int height) {
            this.textureId = textureId;
            this.width = width;
            this.height = height;
            init = true;
        }

        @NonNull
        @Override
        public String toString() {
            return "ReuseItem{" +
                    "textureId=" + textureId +
                    ", usingViewSetNum =" + usingViewSet.size() +
                    ", width=" + width +
                    ", height=" + height +
                    '}';
        }
    }


}
