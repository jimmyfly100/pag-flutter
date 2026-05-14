import 'dart:async';
import 'dart:ffi' as ffi;
import 'dart:io';
import 'dart:typed_data';
import 'dart:ui' as ui;

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/scheduler.dart';
import 'package:flutter/services.dart';

import 'pag.dart';

/// 借鉴 libpag PAGImageView 的纯内存渲染方式：原生侧用 PAGDecoder 把每一帧解码到
/// 共享内存（DirectByteBuffer），Flutter 侧通过 dart:ffi 零拷贝读取并用 RawImage 显示。
/// 整个过程不会向 Flutter TextureRegistry 注册任何 SurfaceProducer，因此可以解决
/// 同屏 PAG 数量过多导致 EGL Surface 耗尽的问题。
///
/// 非 Android 平台会透明回退到 [PAGView]。
class PAGImageView extends StatefulWidget {
  /// 宽高，不建议不设置
  final double? width;
  final double? height;

  /// 二进制动画数据
  final Uint8List? bytesData;

  /// 网络资源，动画链接
  final String? url;

  /// flutter 动画资源路径
  final String? assetName;

  /// asset package
  final String? package;

  /// 初始化时播放进度
  final double initProgress;

  /// 初始化后自动播放
  final bool autoPlay;

  /// 循环次数，-1 表示无限循环
  final int repeatCount;

  /// 开启帧缓存（lazy）：动画第一轮播放时边解码边缓存每一帧的 RGBA，
  /// 第二轮起完全脱离 PAGDecoder，循环播放零额外开销。所有帧缓存填满后还会
  /// 主动释放 native PAGDecoder + Bitmap，节省 native 资源。
  ///
  /// 内存代价 ~ `width * height * 4 * frameCount` 字节，适合循环播放的短小动画。
  final bool cacheAllFramesInMemory;

  /// 限制解码的最大帧率，<=0 表示用动画自身帧率
  final double? maxFrameRate;

  /// 初始化完成
  final PAGCallback? onInit;

  /// 动画开始播放
  final PAGCallback? onAnimationStart;

  /// 动画播放结束（达到 repeatCount）
  final PAGCallback? onAnimationEnd;

  /// 动画被取消（调用 stop）
  final PAGCallback? onAnimationCancel;

  /// 动画进入下一个循环
  final PAGCallback? onAnimationRepeat;

  /// 加载失败时的默认控件构造器
  final Widget Function(BuildContext context)? defaultBuilder;

  static const int REPEAT_COUNT_LOOP = -1;
  static const int REPEAT_COUNT_DEFAULT = 1;

  const PAGImageView.network(
    this.url, {
    this.width,
    this.height,
    this.repeatCount = REPEAT_COUNT_DEFAULT,
    this.initProgress = 0,
    this.autoPlay = false,
    this.cacheAllFramesInMemory = false,
    this.maxFrameRate,
    this.onInit,
    this.onAnimationStart,
    this.onAnimationEnd,
    this.onAnimationCancel,
    this.onAnimationRepeat,
    this.defaultBuilder,
    Key? key,
  })  : bytesData = null,
        assetName = null,
        package = null,
        super(key: key);

  const PAGImageView.asset(
    this.assetName, {
    this.width,
    this.height,
    this.repeatCount = REPEAT_COUNT_DEFAULT,
    this.initProgress = 0,
    this.autoPlay = false,
    this.package,
    this.cacheAllFramesInMemory = false,
    this.maxFrameRate,
    this.onInit,
    this.onAnimationStart,
    this.onAnimationEnd,
    this.onAnimationCancel,
    this.onAnimationRepeat,
    this.defaultBuilder,
    Key? key,
  })  : bytesData = null,
        url = null,
        super(key: key);

  const PAGImageView.bytes(
    this.bytesData, {
    this.width,
    this.height,
    this.repeatCount = REPEAT_COUNT_DEFAULT,
    this.initProgress = 0,
    this.autoPlay = false,
    this.package,
    this.cacheAllFramesInMemory = false,
    this.maxFrameRate,
    this.onInit,
    this.onAnimationStart,
    this.onAnimationEnd,
    this.onAnimationCancel,
    this.onAnimationRepeat,
    this.defaultBuilder,
    Key? key,
  })  : url = null,
        assetName = null,
        super(key: key);

  @override
  State<PAGImageView> createState() => PAGImageViewState();
}

class PAGImageViewState extends State<PAGImageView>
    with SingleTickerProviderStateMixin {
  static const MethodChannel _channel = MethodChannel('flutter_pag_plugin');

  static const String _nativeInit = 'imageView.init';
  static const String _nativeFlush = 'imageView.flush';
  static const String _nativeRelease = 'imageView.release';
  static const String _nativeGetPointLayer = 'imageView.getLayersUnderPoint';

  static const double _defaultSize = 50;

  /// 非 Android 平台直接走 PAGView，外部仍可使用同样的控制接口
  GlobalKey<PAGViewState>? _fallbackKey;

  Ticker? _ticker;
  ui.Image? _currentImage;

  int _renderId = -1;
  int _width = 0;
  int _height = 0;
  int _frameCount = 0;

  /// 一个循环的微秒数
  int _durationUs = 0;

  /// 共享 buffer 的字节地址（native 端 DirectByteBuffer.address）
  int _bufferAddress = 0;
  int _bufferLength = 0;

  bool _isPlaying = false;
  bool _hasNotifiedStart = false;
  int _completedCycles = 0;
  int _renderedFrameIndex = -1;
  int _pendingFrameIndex = -1;
  bool _decoding = false;
  bool _initOk = false;
  bool _disposed = false;

  /// elapsed offset，用于 setProgress / pause / resume 时把时间轴对齐
  Duration _playOffset = Duration.zero;

  /// ticker 上一次回调时的 elapsed，配合 _playOffset 计算实际播放时间
  Duration _lastTickerElapsed = Duration.zero;

  @override
  void initState() {
    super.initState();
    if (!_isImageViewSupported) {
      _fallbackKey = GlobalKey<PAGViewState>();
      return;
    }
    _ticker = createTicker(_onTick);
    _bootstrap();
  }

  bool get _isImageViewSupported => Platform.isAndroid;

  Future<void> _bootstrap() async {
    // 把 widget 期望显示尺寸（dp）换算成目标像素尺寸，让 native 按显示分辨率 down-scale
    // 解码，避免按 PAG 原图大尺寸渲染导致的内存爆炸。
    final dpr = WidgetsBinding.instance.platformDispatcher.implicitView?.devicePixelRatio ?? 1.0;
    final tw = widget.width != null ? (widget.width! * dpr).round() : 0;
    final th = widget.height != null ? (widget.height! * dpr).round() : 0;
    final args = <String, dynamic>{
      'assetName': widget.assetName,
      'package': widget.package,
      'url': widget.url,
      'bytesData': widget.bytesData,
      'cacheAllFrames': widget.cacheAllFramesInMemory,
      'targetWidth': tw,
      'targetHeight': th,
      if (widget.maxFrameRate != null) 'maxFrameRate': widget.maxFrameRate,
    };

    try {
      final dynamic result = await _channel.invokeMethod(_nativeInit, args);
      if (_disposed || result is! Map) {
        if (result is Map) {
          final id = result['renderId'];
          if (id is int) _channel.invokeMethod(_nativeRelease, {'renderId': id});
        }
        return;
      }
      _renderId = result['renderId'] as int;
      _width = (result['width'] as num).toInt();
      _height = (result['height'] as num).toInt();
      _frameCount = (result['frameCount'] as num).toInt();
      _durationUs = (result['duration'] as num).toInt();
      _bufferAddress = (result['bufferAddress'] as num).toInt();
      _bufferLength = (result['bufferLength'] as num).toInt();
      if (_bufferAddress == 0 || _bufferLength <= 0 || _frameCount <= 0) {
        await _channel.invokeMethod(_nativeRelease, {'renderId': _renderId});
        _renderId = -1;
        return;
      }
      _initOk = true;
      if (mounted) setState(() {});
      widget.onInit?.call();

      // 渲染初始帧
      final startFrame = _frameIndexForProgress(widget.initProgress);
      await _renderFrameNow(startFrame);

      if (widget.autoPlay && !_disposed) {
        start();
      }
    } catch (e) {
      debugPrint('PAGImageView init error: $e');
    }
  }

  int _frameIndexForProgress(double progress) {
    if (_frameCount <= 0) return 0;
    final p = progress.clamp(0.0, 1.0);
    final idx = (p * _frameCount).floor();
    return idx >= _frameCount ? _frameCount - 1 : idx;
  }

  void _onTick(Duration elapsed) {
    if (!_isPlaying || _frameCount <= 0 || _durationUs <= 0) return;
    final tickerDelta = elapsed - _lastTickerElapsed;
    _lastTickerElapsed = elapsed;
    _playOffset += tickerDelta;

    if (!_hasNotifiedStart) {
      _hasNotifiedStart = true;
      widget.onAnimationStart?.call();
    }

    final totalUs = _playOffset.inMicroseconds;
    final cycle = totalUs ~/ _durationUs;
    if (widget.repeatCount > 0 && cycle >= widget.repeatCount) {
      _scheduleFrame(_frameCount - 1);
      _isPlaying = false;
      _ticker?.stop();
      widget.onAnimationEnd?.call();
      return;
    }
    if (cycle > _completedCycles) {
      _completedCycles = cycle;
      widget.onAnimationRepeat?.call();
    }
    final inCycleUs = totalUs % _durationUs;
    final idx = ((inCycleUs * _frameCount) ~/ _durationUs);
    _scheduleFrame(idx.clamp(0, _frameCount - 1));
  }

  void _scheduleFrame(int frameIndex) {
    if (frameIndex == _renderedFrameIndex && _pendingFrameIndex == -1) return;
    _pendingFrameIndex = frameIndex;
    if (!_decoding) {
      _drainPendingFrames();
    }
  }

  Future<void> _drainPendingFrames() async {
    _decoding = true;
    while (!_disposed && _pendingFrameIndex != -1) {
      final idx = _pendingFrameIndex;
      _pendingFrameIndex = -1;
      await _renderFrameNow(idx);
    }
    _decoding = false;
  }

  Future<void> _renderFrameNow(int frameIndex) async {
    if (_disposed || _renderId < 0) return;
    try {
      final dynamic ok = await _channel.invokeMethod(
        _nativeFlush,
        {'renderId': _renderId, 'frameIndex': frameIndex},
      );
      if (_disposed || ok != true) return;
      final snapshot = _snapshotBuffer();
      if (snapshot == null) return;
      final image = await _decode(snapshot);
      if (_disposed) {
        image.dispose();
        return;
      }
      final old = _currentImage;
      _currentImage = image;
      _renderedFrameIndex = frameIndex;
      old?.dispose();
      if (mounted) setState(() {});
    } catch (e) {
      debugPrint('PAGImageView render error: $e');
    }
  }

  Uint8List? _snapshotBuffer() {
    if (_bufferAddress == 0 || _bufferLength <= 0) return null;
    final view = ffi.Pointer<ffi.Uint8>.fromAddress(_bufferAddress)
        .asTypedList(_bufferLength);
    // 必须拷贝：共享内存会被下一次 flush 覆盖
    return Uint8List.fromList(view);
  }

  Future<ui.Image> _decode(Uint8List pixels) {
    final completer = Completer<ui.Image>();
    ui.decodeImageFromPixels(
      pixels,
      _width,
      _height,
      ui.PixelFormat.rgba8888,
      completer.complete,
    );
    return completer.future;
  }

  /// 开始/恢复播放
  void start() {
    if (!_isImageViewSupported) {
      _fallbackKey?.currentState?.start();
      return;
    }
    if (!_initOk || _isPlaying) return;
    _isPlaying = true;
    _lastTickerElapsed = Duration.zero;
    if (_playOffset == Duration.zero) {
      _playOffset = Duration(
        microseconds: (widget.initProgress.clamp(0.0, 1.0) * _durationUs).round(),
      );
    }
    _ticker?.start();
  }

  /// 暂停（保留进度）
  void pause() {
    if (!_isImageViewSupported) {
      _fallbackKey?.currentState?.pause();
      return;
    }
    if (!_isPlaying) return;
    _isPlaying = false;
    _ticker?.stop();
  }

  /// 停止并回到 initProgress
  void stop() {
    if (!_isImageViewSupported) {
      _fallbackKey?.currentState?.stop();
      return;
    }
    final wasPlaying = _isPlaying;
    _isPlaying = false;
    _ticker?.stop();
    _playOffset = Duration(
      microseconds: (widget.initProgress.clamp(0.0, 1.0) * _durationUs).round(),
    );
    _lastTickerElapsed = Duration.zero;
    _completedCycles = 0;
    _hasNotifiedStart = false;
    if (_initOk) {
      _scheduleFrame(_frameIndexForProgress(widget.initProgress));
    }
    if (wasPlaying) {
      widget.onAnimationCancel?.call();
    }
  }

  /// 设置进度（0~1）
  void setProgress(double progress) {
    if (!_isImageViewSupported) {
      _fallbackKey?.currentState?.setProgress(progress);
      return;
    }
    if (!_initOk) return;
    final p = progress.clamp(0.0, 1.0);
    _playOffset = Duration(microseconds: (p * _durationUs).round());
    _lastTickerElapsed = _ticker?.isActive == true ? _lastTickerElapsed : Duration.zero;
    _scheduleFrame(_frameIndexForProgress(p));
  }

  /// 获取某一位置的图层名称
  Future<List<String>> getLayersUnderPoint(double x, double y) async {
    if (!_isImageViewSupported) {
      final state = _fallbackKey?.currentState;
      if (state == null) return <String>[];
      return state.getLayersUnderPoint(x, y);
    }
    if (!_initOk) return <String>[];
    final list = await _channel.invokeMethod(
      _nativeGetPointLayer,
      {'renderId': _renderId, 'x': x, 'y': y},
    ) as List?;
    return list?.map((e) => e.toString()).toList() ?? <String>[];
  }

  @override
  Widget build(BuildContext context) {
    if (!_isImageViewSupported) {
      return _buildFallback();
    }
    if (!_initOk || _currentImage == null) {
      return widget.defaultBuilder?.call(context) ??
          SizedBox(
            width: widget.width ?? _defaultSize,
            height: widget.height ?? _defaultSize,
          );
    }
    return SizedBox(
      width: widget.width ?? (_width / 2),
      height: widget.height ?? (_height / 2),
      child: RawImage(
        image: _currentImage,
        fit: BoxFit.fill,
      ),
    );
  }

  Widget _buildFallback() {
    if (widget.bytesData != null) {
      return PAGView.bytes(
        widget.bytesData,
        key: _fallbackKey,
        width: widget.width,
        height: widget.height,
        repeatCount: widget.repeatCount,
        initProgress: widget.initProgress,
        autoPlay: widget.autoPlay,
        onInit: widget.onInit,
        onAnimationStart: widget.onAnimationStart,
        onAnimationEnd: widget.onAnimationEnd,
        onAnimationCancel: widget.onAnimationCancel,
        onAnimationRepeat: widget.onAnimationRepeat,
        defaultBuilder: widget.defaultBuilder,
      );
    }
    if (widget.url != null) {
      return PAGView.network(
        widget.url,
        key: _fallbackKey,
        width: widget.width,
        height: widget.height,
        repeatCount: widget.repeatCount,
        initProgress: widget.initProgress,
        autoPlay: widget.autoPlay,
        onInit: widget.onInit,
        onAnimationStart: widget.onAnimationStart,
        onAnimationEnd: widget.onAnimationEnd,
        onAnimationCancel: widget.onAnimationCancel,
        onAnimationRepeat: widget.onAnimationRepeat,
        defaultBuilder: widget.defaultBuilder,
      );
    }
    return PAGView.asset(
      widget.assetName,
      key: _fallbackKey,
      width: widget.width,
      height: widget.height,
      repeatCount: widget.repeatCount,
      initProgress: widget.initProgress,
      autoPlay: widget.autoPlay,
      package: widget.package,
      onInit: widget.onInit,
      onAnimationStart: widget.onAnimationStart,
      onAnimationEnd: widget.onAnimationEnd,
      onAnimationCancel: widget.onAnimationCancel,
      onAnimationRepeat: widget.onAnimationRepeat,
      defaultBuilder: widget.defaultBuilder,
    );
  }

  @override
  void dispose() {
    _disposed = true;
    _ticker?.dispose();
    _ticker = null;
    _currentImage?.dispose();
    _currentImage = null;
    if (_renderId >= 0) {
      _channel.invokeMethod(_nativeRelease, {'renderId': _renderId});
      _renderId = -1;
    }
    super.dispose();
  }
}
