# My Remote

用 Android 手机查看并操作已授权的 Windows 主屏幕。把手机当作触摸板和键盘，在同一网络下直接连接，外出时也能用移动数据连接家里的电脑。

**[下载 Windows 版](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.3.0/MyRemote.exe) · [下载 Android 版](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.3.0/MyRemote.apk) · [用户手册](docs/用户手册.md) · [更新记录](CHANGELOG.md)**

[![Windows 端的个人密码连接界面，含局域网、互联网和自建中继三个选项](docs/personal.png)](docs/用户手册.md)

## 下载 v1.3.0

日常使用请下载电脑端和手机端。**电脑还需准备 FFmpeg**，两端都不用额外安装组网软件。已有旧版的用户请同时更新两端，并在局域网重新连接一次。

| 文件 | 适用场景 |
| --- | --- |
| [MyRemote.exe](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.3.0/MyRemote.exe) | Windows 10 / 11 x64，被控端，已包含 .NET 运行时 |
| [MyRemote.apk](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.3.0/MyRemote.apk) | Android 8.0 及以上，支持 arm64-v8a、armeabi-v7a、x86_64 |
| [MyRemote-Guide.html](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.3.0/MyRemote-Guide.html) | 含截图的离线用户手册，下载后用浏览器打开 |
| [MyRemote-Relay.zip](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.3.0/MyRemote-Relay.zip) | 仅自建 TLS 中继或异地唤醒桥时需要，含脚本和部署指南 |
| [SHA256SUMS](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.3.0/SHA256SUMS) · [ThirdPartyNotices.txt](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.3.0/ThirdPartyNotices.txt) | 文件校验值与第三方依赖声明 |

[获取最新发布版](https://github.com/Luffy-zeng/mobile_remote/releases/latest) · [查看历史版本](https://github.com/Luffy-zeng/mobile_remote/releases) · [核对下载与签名](docs/安全检查.md)

## 第一次连接

1. **准备电脑**　从 [FFmpeg 官网列出的 Windows 构建](https://ffmpeg.org/download.html#build-windows) 下载支持 H.264 的静态构建，将解压后的 `bin\ffmpeg.exe` 放在 `MyRemote.exe` 旁。已有兼容版本且位于 PATH 时可直接运行。手机安装 APK。
2. **在家绑定**　两端接入同一可信网络。电脑右上角点「个人密码」，手机点「设置密码」，分别设置相同的专用长密码。两端都选「个人密码连接 → 局域网」。
3. **确认身份**　电脑选择家庭网卡并点「开启密码通道」。手机填写对应的 IPv4 地址，点「用个人密码连接」。两端校验值一致，且确认为本人发起时，才在电脑上授权。
4. **试用触控**　画面出现后，单指滑动移动指针，轻点左键，长按右键。双指缩放或平移。点「键盘」发送中文或英文。

只需临时使用一次时，可在两端改选「配对码连接」，互填两组 8 位数字，在电脑允许后从手机连接。意外中断后，原手机可在电脑倒计时的 2 分钟内用匹配的个人密码重连。

## 手机在外，电脑在家

先按上面的步骤完成绑定。手机断开后，电脑关闭局域网密码通道，切到「互联网」并点击「开启互联网通道」。等到「互联网在线」，手机关闭 Wi-Fi，选择「互联网」，点「通过互联网连接」。**无需输入家庭 IP 或映射路由器端口。**

- **外出前**请用移动数据试一次。电脑须保持程序运行、通道开启且桌面解锁，仅在设备所在环境安全时使用。锁屏、睡眠或退出会停用通道。
- **网络中断**后重新点连接即可。电脑记住一部已授权手机。独立密码通道允许手机结束应用后重开连接，不受临时配对倒计时限制。
- **睡眠唤醒**取决于网卡和电源设置。异地唤醒还需要常开的唤醒桥，见[部署说明](docs/部署.md)。

<details>
<summary>查看电脑端的互联网绑定提示</summary>

![首次绑定提示](docs/personal-internet.png)

</details>

## 画质与限制

可选 1080p 或 2K（2560 × 1440），目标 60 fps。互联网模式优先点对点直连，视频开始时仍需公共中继则切到 720p 省流档。断开重连会重新判断路径。

| v1.3.0 测试场景 | 平均显示帧率 | 单秒最低 |
| --- | ---: | ---: |
| 直连 1080p | 54.86 fps | 49 fps |
| 直连 2K | 51.06 fps | 43 fps |
| 强制公共中继 720p | 8.50 fps | 0 fps |

以上使用同一台电脑上的 Android 14 模拟器和动态测试图。真实移动网络表现尚待验证。公共中继有明显延迟和停顿，仅适合应急。详见[测试条件及原始采样](docs/验证.md)。

当前只共享主显示器，不传输声音或文件，不绕过 Windows 锁屏和系统授权。

## 安全与隐私

**仅控制本人拥有或明确获准使用的电脑。** 在电脑点停止按钮或按 `Ctrl + Alt + F10` 可停止共享。手机丢失时，立即在电脑关闭通道、解除授权并更改密码。请勿将 TCP 44228 或 44229 映射到公网。

- 设备签名和 AES-256-GCM 保护应用数据。出厂设置所有副本相同，请在首次使用时修改。内置互联网模式禁止出厂值。
- 选择互联网模式会联系 [Iroh 公共服务](https://www.iroh.computer/pricing)。服务可以看到 IP、连接标识、时间和流量等[元数据](https://docs.iroh.computer/deployment/security-privacy)。局域网直连不依赖该服务。
- Windows EXE 未做 Authenticode 签名。APK 已用项目证书签名。项目尚未经过独立安全审计。

## 更多资料

| 使用与维护 | 工程与验证 |
| --- | --- |
| [用户手册与故障排查](docs/用户手册.md) | [产品规格](docs/产品规格.md) |
| [跨网、自建中继和唤醒](docs/部署.md) | [连接与授权设计](docs/连接设计.md) |
| [版本记录](CHANGELOG.md) | [源码构建和发布](docs/开发与发布.md) |
| [提交非敏感问题](https://github.com/Luffy-zeng/mobile_remote/issues) | [安全检查记录](docs/安全检查.md) |
