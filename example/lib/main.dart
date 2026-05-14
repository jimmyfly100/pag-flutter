
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:pag/pag.dart';

void main() {
  runApp(MyApp());
}

class MyApp extends StatelessWidget {
  @override
  Widget build(BuildContext context) {
    /// use codes below to config cache / multi-thread settings
    // PAG.enableCache(false);
    // PAG.enableMultiThread(false);
    // PAG.setCacheSize(4);   ///default size is 8
    // PAG.enableReuse(false);
    return MaterialApp(
      home: MyHome(),
    );
  }
}

class MyHome extends StatefulWidget {
  // @override
  // _MyHomeState createState() => _MyHomeState();

  @override
  _MyListHomeState createState() => _MyListHomeState();
}

///PAG用于ListView，用于测试加载速度
class _MyListHomeState extends State<MyHome> {
  bool visible = false;
  bool useImageView = false;
  @override
  Widget build(BuildContext context) {
    return Column(
      children: [
        const SizedBox(height: 40,),
        Row(
          children: [
            TextButton(
              child: Container(
                width: 100,
                height: 50,
                alignment: Alignment.center,
                color: Color.fromARGB(255, 100, 255, 100),
                child: Text(visible ? 'Hide' : 'Show'),
              ),
              onPressed: () {
                setState(() {
                  visible = !visible;
                });
              },
            ),
            TextButton(
              child: Container(
                width: 160,
                height: 50,
                alignment: Alignment.center,
                color: useImageView
                    ? const Color.fromARGB(255, 255, 180, 100)
                    : const Color.fromARGB(255, 180, 180, 255),
                child: Text(useImageView ? 'ImageView mode' : 'Surface mode'),
              ),
              onPressed: () {
                setState(() {
                  useImageView = !useImageView;
                });
              },
            ),
          ],
        ),
        Expanded(
            child: Visibility(
              visible: visible,
              child: LayoutBuilder(
                builder: (context, constraints) {
                  const crossAxisCount = 4;
                  const spacing = 4.0;
                  final cellSize =
                      (constraints.maxWidth - spacing * (crossAxisCount - 1) - 8) /
                          crossAxisCount;
                  return GridView.builder(
                    gridDelegate:
                        const SliverGridDelegateWithFixedCrossAxisCount(
                      crossAxisCount: crossAxisCount,
                      mainAxisSpacing: spacing,
                      crossAxisSpacing: spacing,
                      childAspectRatio: 1,
                    ),
                    padding: const EdgeInsets.all(4),
                    itemCount: 800,
                    itemBuilder: (context, index) {
                      // 每 12 个里穿插一个网络资源，便于同时验证 url 路径
                      if (index % 12 == 11) {
                        return _buildPag(
                          url:
                              'https://svipwebwx-30096.sz.gfp.tencent-cloud.com/file1647585475981.pag',
                          width: cellSize,
                          height: cellSize,
                          itemKey: ValueKey('net_$index'),
                        );
                      }
                      return _buildPag(
                        assetName: 'data/${index % 50}.pag',
                        width: cellSize,
                        height: cellSize,
                        itemKey: ValueKey('asset_$index'),
                      );
                    },
                  );
                },
              ),
            )
        ),
      ],
    );
  }

  Widget _buildPag({
    String? assetName,
    String? url,
    double? width,
    double? height,
    Key? itemKey,
  }) {
    if (useImageView) {
      if (assetName != null) {
        return PAGImageView.asset(
          assetName,
          width: width,
          height: height,
          repeatCount: PAGImageView.REPEAT_COUNT_LOOP,
          initProgress: 0.25,
          autoPlay: true,
          cacheAllFramesInMemory: true,
          key: itemKey,
        );
      }
      return PAGImageView.network(
        url,
        width: width,
        height: height,
        repeatCount: PAGImageView.REPEAT_COUNT_LOOP,
        initProgress: 0.25,
        autoPlay: true,
        cacheAllFramesInMemory: true,
        key: itemKey,
      );
    }
    if (assetName != null) {
      return PAGView.asset(
        assetName,
        width: width,
        height: height,
        repeatCount: PAGView.REPEAT_COUNT_LOOP,
        initProgress: 0.25,
        autoPlay: true,
        key: itemKey,
      );
    }
    return PAGView.network(
      url,
      width: width,
      height: height,
      repeatCount: PAGView.REPEAT_COUNT_LOOP,
      initProgress: 0.25,
      autoPlay: true,
      key: itemKey,
    );
  }

}

class _MyHomeState extends State<MyHome> {

  GlobalKey<PAGViewState> _fansDanceKey = GlobalKey<PAGViewState>(debugLabel: _assetFans);
  GlobalKey<PAGViewState> _assetDanceKey = GlobalKey<PAGViewState>(debugLabel: _assetFans);
  GlobalKey<PAGViewState> get assetPagKey => _pagAsset == _assetFans ? _fansDanceKey : _assetDanceKey;

  final GlobalKey<PAGViewState> networkPagKey = GlobalKey<PAGViewState>();
  final GlobalKey<PAGViewState> bytesPagKey = GlobalKey<PAGViewState>();

  Uint8List? bytesData;

  // 本地加载资源
  static const String _assetFans = 'data/fans.pag';
  static const String _assetDance = 'data/dance.pag';
  static const String _assetError = 'data/error.pag';
  String _pagAsset = _assetFans;

  void changeAsset() {
    setState(() {
      _pagAsset = _pagAsset == _assetFans ? _assetDance : _assetFans;
    });
  }

  @override
  void initState() {
    rootBundle.load("data/fans.pag").then((data) {
      setState(() {
        bytesData = Uint8List.view(data.buffer);
      });
    });
    super.initState();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
        appBar: AppBar(
          title: const Text('PAGView example app'),
        ),
        body: SingleChildScrollView(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              ///TODO: PAGView加载本地资源
              Padding(
                padding: EdgeInsets.only(top: 20, left: 12, bottom: 20),
                child: Text(
                  "PAGView加载本地资源：",
                  style: TextStyle(fontSize: 16, fontWeight: FontWeight.w500, color: Colors.black54),
                ),
              ),
              SizedBox(
                width: 100,
                height: 100,
                child: PAGView.asset(
                  _pagAsset,
                  repeatCount: PAGView.REPEAT_COUNT_LOOP,
                  initProgress: 0.25,
                  autoPlay: true,
                  key: assetPagKey,
                ),
              ),
              Padding(
                padding: EdgeInsets.only(left: 12, top: 10),
                child: Row(
                  children: [
                    IconButton(
                      iconSize: 30,
                      icon: const Icon(
                        Icons.pause_circle,
                        color: Colors.black54,
                      ),
                      onPressed: () {
                        // 暂停
                        assetPagKey.currentState?.pause();
                      },
                    ),
                    IconButton(
                      iconSize: 30,
                      icon: const Icon(
                        Icons.play_circle,
                        color: Colors.black54,
                      ),
                      onPressed: () {
                        //播放
                        assetPagKey.currentState?.start();
                      },
                    ),
                    IconButton(
                        iconSize: 30,
                        icon: const Icon(
                          Icons.published_with_changes_sharp,
                          color: Colors.black54,
                        ),
                        onPressed: changeAsset),
                    Text(
                      "<= 请点击控制动画（可切换）",
                      style: TextStyle(fontSize: 14, fontWeight: FontWeight.w500, color: Colors.black54),
                    ),
                  ],
                ),
              ),

              /// TODO: PAGView加载网络资源
              Padding(
                padding: EdgeInsets.only(top: 50, left: 12, bottom: 20),
                child: Text(
                  "PAGView加载网络资源：",
                  style: TextStyle(fontSize: 16, fontWeight: FontWeight.w500, color: Colors.black54),
                ),
              ),
              PAGView.network(
                "https://svipwebwx-30096.sz.gfp.tencent-cloud.com/file1647585475981.pag",
                repeatCount: PAGView.REPEAT_COUNT_LOOP,
                initProgress: 0.25,
                autoPlay: true,
                key: networkPagKey,
              ),
              Padding(
                padding: EdgeInsets.only(left: 12, top: 10),
                child: Row(
                  children: [
                    IconButton(
                      iconSize: 30,
                      icon: const Icon(
                        Icons.pause_circle,
                        color: Colors.black54,
                      ),
                      onPressed: () {
                        // 暂停
                        networkPagKey.currentState?.pause();
                      },
                    ),
                    IconButton(
                      iconSize: 30,
                      icon: const Icon(
                        Icons.play_circle,
                        color: Colors.black54,
                      ),
                      onPressed: () {
                        // 播放
                        networkPagKey.currentState?.start();
                      },
                    ),
                    Text(
                      "<= 请点击控制动画",
                      style: TextStyle(fontSize: 14, fontWeight: FontWeight.w500, color: Colors.black54),
                    ),
                  ],
                ),
              ),

              /// TODO: PAGView加载二进制资源
              Padding(
                padding: EdgeInsets.only(top: 50, left: 12, bottom: 20),
                child: Text(
                  "PAGView加载二进制资源：",
                  style: TextStyle(fontSize: 16, fontWeight: FontWeight.w500, color: Colors.black54),
                ),
              ),
              Visibility(
                  visible: bytesData?.isNotEmpty == true,
                  child: PAGView.bytes(
                    bytesData,
                    repeatCount: PAGView.REPEAT_COUNT_LOOP,
                    initProgress: 0.25,
                    autoPlay: true,
                    key: bytesPagKey,
                  )),
              Padding(
                padding: EdgeInsets.only(left: 12, top: 10),
                child: Row(
                  children: [
                    IconButton(
                      iconSize: 30,
                      icon: const Icon(
                        Icons.pause_circle,
                        color: Colors.black54,
                      ),
                      onPressed: () {
                        // 暂停
                        bytesPagKey.currentState?.pause();
                      },
                    ),
                    IconButton(
                      iconSize: 30,
                      icon: const Icon(
                        Icons.play_circle,
                        color: Colors.black54,
                      ),
                      onPressed: () {
                        // 播放
                        bytesPagKey.currentState?.start();
                      },
                    ),
                    Text(
                      "<= 请点击控制动画",
                      style: TextStyle(fontSize: 14, fontWeight: FontWeight.w500, color: Colors.black54),
                    ),
                  ],
                ),
              ),


              /// TODO: PAGView加载二进制资源
              Padding(
                padding: EdgeInsets.only(top: 20, left: 12, bottom: 20),
                child: Text(
                  "PAGView加载失败的默认占位图：",
                  style: TextStyle(fontSize: 16, fontWeight: FontWeight.w500, color: Colors.black54),
                ),
              ),
              SizedBox(
                width: 100,
                height: 100,
                child: PAGView.asset(
                  _assetError,
                  repeatCount: PAGView.REPEAT_COUNT_LOOP,
                  initProgress: 0.25,
                  autoPlay: true,
                  defaultBuilder: (context){
                    return Container(
                      color: Colors.grey,
                      alignment: Alignment.center,
                      margin: EdgeInsets.all(16),
                      child: Text("load fail"),
                    );
                  },
                ),
              ),
            ],
          ),
        ));
  }
}
