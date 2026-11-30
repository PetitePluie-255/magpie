Magpie Mobile 0.1.0 — 安卓社区适配预览版

基于 yetone/magpie 的官方 Android ARM64 命令行核心 v0.1.5194。
这是非官方独立 APK，使用手机本地的核心服务和内置 Web 界面，不需要 Root、Termux 或电脑常驻。

设备要求
Android 8.0 或更高，ARM64 处理器。当前 APK 不包含 32 位和 x86 版本。
需要可正常工作的 Android System WebView。

使用
1. 安装 APK，打开 Magpie Mobile，允许通知以便从通知栏管理服务。
2. 在 Providers（提供商）页面添加 API 服务，填入自己的地址和密钥。
3. 在支持自定义接口的安卓客户端中填写：
   OpenAI 兼容地址：http://127.0.0.1:3425/v1
   Anthropic 兼容地址：http://127.0.0.1:3425
   本机客户端 API Key：magpie
   模型名称以网关返回的模型列表为准。
4. 返回键可选择“返回桌面”或“停止并退出”；通知栏也有停止服务按钮。
   返回键 → 更多，可以查看启动日志和版本信息。
5. 界面语言跟随系统/上游设置，可在 Magpie 设置里选择简体中文。

已验证
Android 14 ARM64 模拟器：安装、界面加载、提供商配置、模型列表读取、普通请求转发、
SSE 流式转发、返回桌面后继续服务、管理接口访问鉴权。
实际请求转发使用本地模拟模型服务，没有使用真实付费账号。
另验证了系统 DNS 与对 example.com 的 HTTPS 证书校验连接。
APK 已验证 v2/v3 签名及安装包对齐。

范围与限制
这版优先提供本地网关和管理功能，不包含 Claude Code、Codex CLI、Bun/Node 或 Termux 环境。
需要外部命令行工具、插件运行时、桌面系统集成的功能，可能不可用。
真实订阅账号登录、所有第三方插件、长时间锁屏和厂商后台管理行为尚未验证。
后台服务仍受 Android 和手机厂商的后台策略管理。
请通过安装新版 APK 更新；本预览版没有适配上游桌面程序的自更新流程。
配置和账号保存在本应用私有目录；卸载/清除应用数据会移除它们。
默认仅在本机监听；没有预装账号、API Key 或远端服务器。

实现说明
官方 Go 核心保持原始字节，SHA-256：
db1e5d70fe20e5fcb1cc996ce516f8d63334bbf6e0ef5bc69ed60019d40f4102
核心作为应用安装目录中的可执行文件启动，由前台服务管理。
管理页面只加载本地地址，外部网页交给系统浏览器。
由于独立 APK 中的纯 Go 核心不能直接使用 Android DNS，内置一个仅监听回环地址、
带随机鉴权的网络转接服务，通过 Android 系统解析域名；HTTPS 只做字节隧道，
TLS 和证书校验仍由核心完成。自定义“直连”会绕过这层适配，建议保留默认网络选项。
本适配默认设置 DO_NOT_TRACK=1，关闭自动发现其他应用的订阅账号。

从源码构建
需要 Python 3、JDK 17 和 Android SDK。
当前 build.py 使用 build-tools 36.0.0 与 platforms/android-37.0/android.jar；
ANDROID_HOME 可指定 SDK 位置，JAVA_HOME 可指定 JDK。安装目标 SDK 为 35。

python3 fetch_core.py
python3 build.py

网络需要镜像时可显式指定，下载后仍强制校验官方哈希：
python3 fetch_core.py --mirror https://gh-proxy.com/

默认输出 dist/Magpie-Mobile-0.1.0-arm64.apk。
APK_OUTPUT 可修改输出路径；APK_KEYSTORE 可指定签名文件。
默认签名文件保存在项目旁 magpie-signing/mobile.p12，必须妥善保留，后续使用相同签名
才能覆盖升级。源码包不含这次 APK 的签名私钥，重新生成签名后需要卸载旧包再安装。
首次构建会自动创建仅供本地预览的签名。正式分发应调整 build.py 的签名配置。

上游项目：https://github.com/yetone/magpie
官方核心发布：https://github.com/yetone/magpie-releases/releases/tag/v0.1.5194
上游 MIT 许可证与第三方声明保留于 app/src/main/assets/。
