## 1.0.11
* 新增 `PAGImageView`：借鉴 libpag PAGImageView 的实现，Android 上通过 `PAGDecoder` 把每一帧渲染到一块
  共享内存（DirectByteBuffer），Flutter 侧通过 `dart:ffi` 零拷贝读取并用 `RawImage` 显示。整个过程不
  向 Flutter `TextureRegistry` 注册任何 SurfaceProducer，从根本上解决了同屏 PAG 动画过多导致 EGL
  Surface / HardwareBuffer 资源耗尽的问题。
* `PAGImageView` 的 `cacheAllFramesInMemory` 走 lazy 缓存策略：动画第一轮播放时边解码边把每一帧的
  RGBA 缓存下来，第二轮起完全脱离 `PAGDecoder`，循环播放零额外解码开销；所有帧缓存填满后还会
  主动释放 native `PAGDecoder` + `Bitmap` 进一步节省资源。配合 `maxFrameRate` 可控制解码帧率上限。
* API 与 `PAGView` 完全对齐，包含 `start/pause/stop/setProgress/getLayersUnderPoint` 控制接口
  及全套播放事件回调；非 Android 平台透明回退到 `PAGView`，无需用户判断平台。

## 1.0.10
* 修复 Flutter 3.27+ 上 Impeller(Vulkan) 后端在 App 进入后台 / 低内存场景下崩溃的问题
  （`Unable to allocate Vulkan Image: ErrorInitializationFailed` → `Check failed: back_texture`）。
  原因是没有为 `SurfaceProducer` 注册生命周期回调，Surface 被 Flutter 销毁后插件仍持有失效的
  `PAGSurface` 继续 flush。现在监听 `onSurfaceCreated/onSurfaceDestroyed`，在销毁时暂停动画
  并释放旧的 `PAGSurface`，恢复时重建并继续渲染。

## 1.0.8
* 增加相同资源路径则复用的功能，可设置关闭

## 1.0.7
* 修复1.0.6安卓代码未正确包含的问题

## 1.0.6
* 提升libpag库版本
* 安卓库提升kotlin-gradle-plugin版本
* 安卓原生侧添加缓存，加快加载速度
* 安卓原生侧支持多线程，优化卡顿情况
* ！！！未正确发布，不可用！！！

## 1.0.5
* 增加鸿蒙支持

## 1.0.4
* 增加展位图参数

## 1.0.3
* 删除gradle无用引用

## 1.0.2
* 修正Android repeatCount空异常

## 1.0.1
* 修正命名规范的疏漏，podspec未修改

## 1.0.0
* 封装PAG动画使用方式
* 支持二进制、网络连接、资源文件等加载方式
* 提供动画流程中的事件监听，与原生API一致

