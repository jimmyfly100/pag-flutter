# 项目介绍
为Flutter打造的PAG动画组件，以外接纹理的方式实现。

**注：如果遇到使用问题请在本仓库提 issue 与作者讨论，或直接提交 pr 参与共建。**

[**PAG官网**](https://pag.art/)

# 快速上手
Flutter侧通过PAGView来使用动画

### 引用
```
dependencies:
  pag: 1.0.0
```

Android端混淆文件中配置，避免影响
```
-keep class org.libpag.**{*;}
```

### 使用本地资源
```
PAGView.asset(
    "assets/xxx.pag", //flutter侧资源路径
    repeatCount: PagView.REPEAT_COUNT_LOOP, // 循环次数
    initProgress: 0.25, // 初始进度
    key: pagKey,  // 利用key进行主动调用
    autoPlay: true, // 是否自动播放
  )
```
### 使用网络资源
```
PAGView.url(
    "xxxx", //网络链接
    repeatCount: PagView.REPEAT_COUNT_LOOP, // 循环次数
    initProgress: 0.25, // 初始进度
    key: pagKey,  // 利用key进行主动调用
    autoPlay: true, // 是否自动播放
  )
```
### 使用二进制数据
```
PAGView.bytes(
    "xxxx", //网络链接
    repeatCount: PagView.REPEAT_COUNT_LOOP, // 循环次数
    initProgress: 0.25, // 初始进度
    key: pagKey,  // 利用key进行主动调用
    autoPlay: true, // 是否自动播放
  )
```
### 可以在PAGView中加入回调参数
以下回调与原生PAG监听对齐
```
PAGView.asset(
    ...
    onAnimationStart: (){  // 开始
      // do something
    },
    onAnimationEnd: (){   // 结束
      // do something
    },
    onAnimationRepeat: (){ // 重复
      // do something
    },
    onAnimationCancel: (){ // 取消
      // do something
    },
```

### 通过key获取state进行主动调用
```
  final GlobalKey<PAGViewState> pagKey = GlobalKey<PAGViewState>();
  
  //传入key值
  PAGView.url(key:pagKey）
  
  //播放
  pagKey.currentState?.start();
  
  //暂停
  pagKey.currentState?.pause();  
  
  //停止
  pagKey.currentState?.stop();  
  
  //设置进度
  pagKey.currentState?.setProgress(xxx);
  
  //获取坐标位置的图层名list
  pagKey.currentState?.getLayersUnderPoint(x,y);
```

# PAGImageView（Android 适用，绕开 Surface 数量限制）

`PAGView` 通过 SurfaceProducer 共享纹理实现 GPU 直渲，单屏 PAG 数量过多时（数十至上百个）会受 EGL Surface
/ HardwareBuffer 上限影响。`PAGImageView` 借鉴 libpag PAGImageView 的实现思路，在原生侧用 `PAGDecoder`
把每一帧解码到一块共享内存，Flutter 侧通过 `dart:ffi` 零拷贝读取并用 `RawImage` 显示，全程不创建任何
Flutter `SurfaceProducer`，因此可以承载任意多个同屏动画。

非 Android 平台上 `PAGImageView` 会透明回退到 `PAGView`，无需用户做平台判断。

### 何时使用

- 同屏 PAG 数量较多（列表、聊天表情包等）
- 出现 `Unable to allocate Vulkan Image`、`onSurfaceDestroyed` 频繁回调等 surface 资源压力相关日志
- 不依赖与 Flutter 内容做复杂混合（基于 RawImage 的常规 alpha 合成已足够）

### 使用方式

`PAGImageView` 的构造函数与 `PAGView` 完全对齐，并额外提供两个能力：

```
PAGImageView.asset(
  'data/xxx.pag',
  repeatCount: PAGImageView.REPEAT_COUNT_LOOP,
  initProgress: 0.25,
  autoPlay: true,
  // 开启后：第一轮播放时边解码边缓存每一帧 RGBA，第二轮起完全脱离 PAGDecoder，
  // 循环播放零额外解码开销，所有帧缓存填满后还会主动释放 native decoder。
  // 内存代价 ~ width*height*4*frameCount 字节，适合循环播放的小动画。
  cacheAllFramesInMemory: true,
  maxFrameRate: 30,              // 可选，限制解码帧率
)
```

`start/pause/stop/setProgress/getLayersUnderPoint` 等控制接口与 `PAGView` 一致，可通过
`GlobalKey<PAGImageViewState>` 主动调用。

