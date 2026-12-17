# My Remote

用 Android 手机控制 Windows 电脑。两端只需设置相同的个人密码，在可信局域网授权一次。之后电脑点「开启连接」，手机点「连接电脑」。应用自动查找地址，画面和操作只在两端直传。

## 下载 v1.6.0

[Windows x64](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.6.0/MyRemote.exe) · [Android 8+](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.6.0/MyRemote.apk) · [离线手册](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.6.0/MyRemote-Guide.html) · [SHA-256](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.6.0/SHA256SUMS) · [第三方声明](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.6.0/ThirdPartyNotices.txt)

请同时更新两端。电脑需要 [FFmpeg](https://ffmpeg.org/download.html#build-windows)，可放在程序旁或加入 PATH。已在上一版完成直连授权的用户可直接升级，保留密码和设备身份。Windows 程序未签名，运行前核对校验表。自行编译的 APK 使用不同签名。

![Windows 电脑端，个人密码和两种连接方式](docs/windows.png)

## 连接和隐私

| 方式 | 使用场景 | 数据路径 |
| --- | --- | --- |
| 局域网 | 首次授权、同网使用、避免公共发现 | 局域网广播查找，随后本地加密直连 |
| 互联网 | 电脑在家，手机使用移动数据或其他 Wi-Fi | 优先查找局域网，跨网用公共服务交换加密地址，再由手机与电脑通过 QUIC 直连 |

个人密码仅用于两端的认证。已授权设备还需要本机签名密钥。出厂密码不能建立连接。电脑按 **Ctrl + Alt + F10** 可以停止共享，锁屏会暂停画面和输入。

互联网模式下，公共发现服务可见出口 IP、时间和使用频率。地址消息以配对时生成的随机密钥加密。服务不接收桌面、输入或个人密码。[EMQX 公共测试服务](https://www.emqx.com/en/mqtt/public-mqtt5-broker)没有本产品的可用性保障。若不希望向该服务暴露元数据，两端都选择局域网。不会自动修改防火墙、绕过 VPN 或转用中继。网络没有可达直连路径时，自动发现无法解决连通性问题。

## 使用与验证

默认等比例铺满。顶部下滑查看帧率、回显时间或断开，底部上滑操作工具。提供 1080p 和 2K，实际帧率取决于网络和编解码能力。请先用 1080p 试连。

[用户手册](docs/用户手册.md) · [产品规格](docs/产品规格.md) · [连接与授权](docs/连接设计.md) · [跨网排查](docs/互联网直连方案.md) · [安全检查](docs/安全检查.md) · [性能记录](docs/验证.md) · [开发与发布](docs/开发与发布.md) · [更新记录](CHANGELOG.md)
