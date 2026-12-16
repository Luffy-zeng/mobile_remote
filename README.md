# My Remote

用 Android 手机查看并操作已授权的 Windows 主屏幕。把手机当作触摸板和键盘，在同一网络下直接连接，外出时可通过移动数据直连具备公网入口的家庭电脑。

**[下载 Windows 版](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.5.0/MyRemote.exe) · [下载 Android 版](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.5.0/MyRemote.apk) · [用户手册](docs/用户手册.md) · [更新记录](CHANGELOG.md)**

[![Windows 端的个人密码连接界面，含局域网、互联网和自建中继三个选项](docs/personal-internet.png)](docs/用户手册.md)

## 下载 v1.5.0

日常使用请下载电脑端和手机端。**电脑还需准备 FFmpeg**，两端都不用额外安装组网软件。要使用双向直连与锁屏恢复，请更新两端。v1.4 系列已绑定的设备可保留绑定。更早版本需升级两端，在局域网重新连接一次。

| 文件 | 适用场景 |
| --- | --- |
| [MyRemote.exe](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.5.0/MyRemote.exe) | Windows 10 / 11 x64，被控端，已包含 .NET 运行时 |
| [MyRemote.apk](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.5.0/MyRemote.apk) | Android 8.0 及以上，支持 arm64-v8a、armeabi-v7a、x86_64 |
| [MyRemote-Guide.html](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.5.0/MyRemote-Guide.html) | 含截图的离线用户手册，下载后用浏览器打开 |
| [MyRemote-Relay.zip](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.5.0/MyRemote-Relay.zip) | 仅自建 TLS 中继或异地唤醒桥时需要，含脚本和部署指南 |
| [SHA256SUMS](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.5.0/SHA256SUMS) · [ThirdPartyNotices.txt](https://github.com/Luffy-zeng/mobile_remote/releases/download/v1.5.0/ThirdPartyNotices.txt) | 文件校验值与第三方依赖声明 |

[获取最新发布版](https://github.com/Luffy-zeng/mobile_remote/releases/latest) · [查看历史版本](https://github.com/Luffy-zeng/mobile_remote/releases) · [核对下载与签名](docs/安全检查.md)

## 第一次连接

1. **准备电脑**　从 [FFmpeg 官网列出的 Windows 构建](https://ffmpeg.org/download.html#build-windows) 下载支持 H.264 的静态构建，将解压后的 `bin\ffmpeg.exe` 放在 `MyRemote.exe` 旁。已有兼容版本且位于 PATH 时可直接运行。手机安装 APK。
2. **在家绑定**　两端接入同一可信网络。电脑右上角点「个人密码」，手机点「设置密码」，分别设置相同的专用长密码。两端都选「个人密码连接 → 局域网」。
3. **确认身份**　电脑选择家庭网卡并点「开启密码通道」。手机填写对应的 IPv4 地址，点「用个人密码连接」。两端校验值一致，且确认为本人发起时，才在电脑上授权。
4. **试用触控**　画面出现后，单指滑动移动指针，轻点左键，长按右键。默认等比例铺满，双指平移或缩放。顶部下滑查看帧率、延迟或断开，底部上滑展开键盘，点「完整」查看全部桌面。

只需临时使用一次时，可在两端改选「配对码连接」，互填两组 8 位数字，在电脑允许后从手机连接。意外中断后，原手机可在电脑倒计时的 2 分钟内用匹配的个人密码重连。

## 手机在外，电脑在家

**v1.5.0 的「互联网」只走家庭直连，不使用公共节点、中继或组网应用。** 旧版显示的「互联网在线」无法判断手机能否连通。首次使用或地址变化时，请在家中用自定义密码连接以同步地址。

1. 手机断开后，电脑点「关闭密码通道」，选「互联网」，核对家庭网卡，点「跨网帮助」查看自动检测结果。
2. 两端都有公网 IPv6 时，在自家路由器 IPv6 防火墙只允许 UDP 44230 到帮助中显示的电脑 IPv6。手机使用自动地址。若改用路由器公网 IPv4，将 UDP 44230 转发到电脑同一端口，手机在「直连地址」填自家公网 IP 或域名。
3. Windows 在家庭专用网络上仅对本应用放行相应 UDP 入站。电脑点「开启互联网直连」。显示「等待直连」后，手机改用其他网络（移动数据或另一部手机的热点），选「互联网」，点「通过互联网连接」。看到实时画面并试过点击，才能确认外网可用。

**无卡手机连热点时**，保留 Wi-Fi。若单向超时且两端有公网 IPv6，请在电脑展开「双向直连」。电脑地址变动时先把「电脑地址码」导入手机「直连地址」，再把手机「双向直连码」粘贴到电脑并开启直连。可通过自己的微信文件传输助手交换加密码。详见[双向直连步骤](docs/用户手册.md#无卡手机连另一部手机的热点)。

**手机使用 VPN 时**，默认按钮跟随 Android 当前网络。若 VPN 缺少 IPv6 路由或限制 UDP，可在系统允许时点「用移动数据直连 → 本次使用」。本次远控和手填域名解析可使用运营商网络，可能产生流量费。断开后应用恢复跟随系统。新版会实际尝试已绑定的家庭地址，未发现公网 IPv6 不会直接中止连接。详见[手机网络选择与限制](docs/用户手册.md)。

**如果家庭宽带只有运营商共享 IPv4，且没有可达的 IPv6，纯直连可能无法建立。** 请查看[直连方案和路由器排查](docs/互联网直连方案.md)。不要关闭防火墙或开启 DMZ。地址改变后需重新同步或更新指定地址。

- **外出前**请用移动数据试一次。电脑须保持程序运行、通道开启且桌面解锁，仅在设备所在环境安全时使用。已连接时会阻止系统自动睡眠。锁屏即暂停采集和输入，在电脑正常解锁后到手机点「继续远控」。等待中锁屏、实际睡眠或退出会停用通道。
- **网络中断**后重新点连接即可。电脑记住一部已授权手机。独立密码通道允许手机结束应用后重开连接，不受临时配对倒计时限制。
- **睡眠唤醒**取决于网卡和电源设置。异地唤醒还需要常开的唤醒桥，见[部署说明](docs/部署.md)。

## 画质与限制

可选 1080p 或 2K（2560 × 1440），目标 60 fps。互联网直连初始视频码率为 8 和 12 Mbit/s，发送阻塞时逐级降低，链路恢复后逐步回升。手机在网络包到达间隔内继续提交已解码画面。

v1.5.0 在 Android 真机连接移动热点、电脑使用另一条宽带的 IPv6 双向直连测试中，1080p 平均显示 53.31 fps，单秒最低 43 fps。2K 平均 50.52 fps，单秒最低 38 fps。每档统计 29 个完整秒。仅代表本次链路和负载。

v1.4.0 在 Windows 与 Android 模拟器之间模拟每方向至少 20 ms 延迟、20 Mbit/s 带宽，两档各采样 37 秒。

| 视频档位 | 平均显示帧率 | 单秒最低 | 平均心跳回显 |
| --- | ---: | ---: | ---: |
| 1080p | 50.89 fps | 33 fps | 90.6 ms |
| 2K | 47.70 fps | 31 fps | 96.0 ms |

早期测试有低于 30 fps 的情况。见[测试条件及原始采样](docs/验证.md)。端到端体验取决于两端设备、家庭上行、丢包和网络拥塞。

当前只共享主显示器，不传输声音或文件，不绕过 Windows 锁屏和系统授权。

## 安全与隐私

**仅控制本人拥有或明确获准使用的电脑。** 在电脑点停止按钮或按 `Ctrl + Alt + F10` 可停止共享。手机丢失时，立即在电脑关闭通道、解除授权并更改密码。请勿将 TCP 44228 或 44229 映射到公网。

- 设备签名和 AES-256-GCM 保护应用数据。出厂设置所有副本相同，请在首次使用时修改。内置互联网模式禁止出厂值。
- 公网地址在已授权的局域网会话中同步。只有显式填写域名时才使用系统 DNS 解析目标。运营商仍能观察连接双方地址、时间和流量。
- Windows EXE 未做 Authenticode 签名。APK 已用项目证书签名。项目尚未经过独立安全审计。

## 更多资料

| 使用与维护 | 工程与验证 |
| --- | --- |
| [用户手册与故障排查](docs/用户手册.md) | [产品规格](docs/产品规格.md) |
| [跨网、自建中继和唤醒](docs/部署.md) | [连接与授权设计](docs/连接设计.md) |
| [版本记录](CHANGELOG.md) | [源码构建和发布](docs/开发与发布.md) |
| [提交非敏感问题](https://github.com/Luffy-zeng/mobile_remote/issues) | [安全检查记录](docs/安全检查.md) |
