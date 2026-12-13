Magpie Mobile — Android ARM64 社区适配

这是 yetone/magpie 的独立安卓宿主，Android 8.0+、ARM64，无需 Root 或 Termux。
复用上游 Web 界面，从对应正式版本源码构建带搜索兼容补丁的安卓核心；核心进程、数据和网关在手机本地运行。
App 没有内置账号或 API Key。

插件运行时
APK 内置经官方压缩包与可执行文件 SHA-256 校验的 Android ARM64 Bun。
系统将它安装到原生库目录，核心通过 MAGPIE_BUN 使用；安装和运行普通 JS 插件无需 Root。
旧版下载到缓存的 Bun 不再执行，Bun 本身随 APK 更新，插件包仍由核心独立安装和更新。
依赖额外系统命令、原生扩展或桌面功能的插件仍需各自验证安卓兼容性。
插件登录遵循“设置 → 隐私 → 订阅账号”的开关；安卓宿主不再强制关闭订阅账号。
若你曾手动关闭此项，需要自行打开后登录，升级不会覆盖你的隐私选择。

下载与更新
从本 fork 的 Releases 获取 Magpie-Mobile-arm64.apk。
首次需手动安装带 APK 更新入口的版本；旧的 0.1.0 预览版没有这个入口。
之后使用与 PC 相同的页面内“更新”按钮；只有发现新版时显示，不再额外占用顶部一栏。
也可在“设置 → 关于 → 版本”中检查或下载更新。打开应用时的定期检查只更新按钮状态，不自动弹窗。
应用检查本 fork 的正式 Release、文件哈希、包名、版本号和现有安装签名，再由安卓系统确认安装。
首次使用安装入口时，系统可能要求允许 Magpie Mobile 安装应用。
通知栏可查看下载进度；应用重开后可继续检查未完成的下载。
GitHub 直连不通时，可在更新对话框选择“备用下载”，经 gh-proxy.com 下载公开 APK。
更新元数据仍来自 GitHub API，哈希、包名和既有签名校验不变；不会把账号或 API Key 发给镜像。
下载中点击页面“更新”按钮可取消下载、查看进度或改用备用线路。
按钮可隐藏 3 天，也可在设置中关闭；从旧版升级时恢复显示一次，之后保留自己的选择。
设置中显示 APK 版本；不适用于安卓的桌面核心自动更新、渠道、镜像设置被收起。
上游核心自更新在 Android 中关闭，WebView 的核心更新 API 转到 APK 更新提示。

DSH Go 如何配置 Magpie
1. 打开 Magpie，保持本地服务运行。
2. 在 Magpie → 提供商 → Volcengine Ark 中选择 Agent Plan，填写火山引擎 Key。
   Agent Plan 的地址为 https://ark.cn-beijing.volces.com/api/plan/v3。
   选择 ark-code-latest 或你套餐支持的模型。
3. 打开 DSH Go → 设置 → 模型 → 添加渠道。
   名称：Magpie
   兼容协议：OpenAI
   Base URL：http://127.0.0.1:3425/v1
   API Key：magpie（本机网关的密钥，不是火山引擎 Key）
4. 点“获取模型”，选中所需模型，保存，再从对话顶部的模型选择器选中它。
   必须使用 Magpie 返回的完整模型 ID，例如 volcengine/ark-code-latest；前缀以自己的提供商 ID 为准。
5. 两个应用都在同一手机上运行时才能使用 127.0.0.1。

DSH 的搜索插件有独立的 Messages 地址与模型设置，聊天模型选择不会自动同步到搜索插件。
搜索插件接入同一网关时，Messages Base URL 为 http://127.0.0.1:3425/v1，模型使用完整的提供商/模型 ID。
Magpie 的 searchAll 关闭时，支持原生搜索的供应商自行搜索；开启后由 Magpie 的 searcher 接管。
搜索兼容补丁保留 Ark 放在 output_text.annotations 中的真实 url_citation，转换为 DSH 读取的结构化来源。
补丁不从模型回答正文中的网址生成搜索来源。

Agents
全新安装默认显示 Agents；已有明确的网关模式选择会保留。
安装 DSH Go（io.github.ccch1mneyyy.dsh_app）并为 Magpie 授予 root 后，启动时会识别其内置引擎与 web profile。
实际配置目录为 /data/user/0/io.github.ccch1mneyyy.dsh_app/files/runtime/rootfs/root/.dsh。
Agent 页中的 DeepSeek Harness 会带有 DSH Go 引擎版本标签；未接入时，可在“显示全部”中展开。
普通网关进程保持应用自身 UID，root 仅用于有明确文件列表的配置桥接；需要支持 su -M 的 root 管理器。
桥接只读取模型配置、凭据文件和 profile 定义，不读取会话数据库、附件或聊天记录。
扫描和后台刷新仅从原文件读取；上游核心在副本中自动更新模型列表的行为不会写回 DSH Go。
只有在 Magpie 中主动接入或选择模型才提交配置；写回校验旧哈希、传输哈希，并保留原 UID/GID、文件权限与 SELinux 标签。
原文件发生并发修改时重新读取并提示重选；每次覆盖前的副本保存在 Magpie 私有目录 files/dsh-go-backups 中。
无 root 时仍可按上面的网关方式手动接入。其他 App、DSH Go 的命令执行、MCP/技能及会话同步尚未适配。

自动构建与发布
工作流：.github/workflows/android-apk.yml，名称 Android APK。
默认分支必须含此工作流。本 fork 使用 feat/android-app 作为默认分支；main 保留为上游基线。
每六小时检查 yetone/magpie-releases 的最新正式发布；也可手动运行。
它跟踪正式发布版本，先校验官方 Android ARM64 资产，再检出上游对应版本标签。
android/core-patches/search-citations.patch 提供兼容辅助文件，android/patch_core.py 在明确的 Go 声明与解码入口接入，保留入口周围的上游逻辑。
工作流分开显示源码准备、搜索回归、核心编译三个阶段；入口缺失或匹配不唯一时停止，不会绕过适配发布。
通过搜索回归后从源码构建核心，不会自动合并上游 main。适配或测试失败时需同步上游、检查是否已有对应修复并刷新适配。
相同核心哈希与安卓源码已经发布时跳过；安卓源码或工作流变动也会触发新构建。
工作流校验官方资产 SHA-256，使用持久签名构建并校验 APK，发布 APK、SHA256SUMS 和 android-update.json。
Release 说明嵌入相同的更新 JSON，App 经 GitHub API 读取，无需额外下载元数据资产。
versionCode 为 1000000 + 工作流 run_number；保持本工作流身份和签名密钥稳定，避免升级序号倒退。

首次配置 fork 的 Secrets（本 fork 已配置，不要把密钥提交到 git）：
ANDROID_KEYSTORE_B64：签名 PKCS12 文件的 base64
ANDROID_KEYSTORE_PASSWORD：签名文件密码
仓库变量 ANDROID_SIGNING_CERT_SHA256：既有 APK 签名证书 SHA-256。
默认 alias 为 magpie-mobile，可通过 APK_KEY_ALIAS 调整本地构建。
丢失或更换签名密钥会破坏已安装应用的覆盖升级能力。

本地构建
需要 Python 3、Git、Go（版本以 go.mod 为准）、JDK 17、Android SDK build-tools 与 platform。
python3 android/fetch_core.py
python3 android/build_core.py --lock android/core.json
python3 android/fetch_bun.py
CORE_LOCK_PATH=android/.local/patched-core.json python3 android/build.py
SDK 从 ANDROID_HOME 读取，默认使用 Mac 的 ~/Library/Android/sdk。
自动选取已安装的最高 SDK/platform；ANDROID_BUILD_TOOLS、ANDROID_PLATFORM 可显式指定。
默认核心版本由 android/core.json 固定；源码构建另写 android/.local/patched-core.json，包含补丁核心哈希与 officialSha256。
CI 使用已校验的上游发布计划作为临时 core lock。
本地默认执行完整流程；工作流使用 build_core.py 的 --stage prepare/test/build，源码保存在 android/.local/core-source。
准备阶段要求新目录，编译阶段确认源码 HEAD 对应计划中的正式标签。
更新清单分别记录官方资产哈希、补丁核心哈希及上游源码提交，避免自动跟踪时重复构建。
CORE_LOCK_PATH、APP_VERSION_CODE、APP_VERSION_NAME、UPDATE_REPOSITORY、APK_OUTPUT 可覆盖构建参数。
APK_KEYSTORE、APK_KEYSTORE_PASSWORD、APK_KEY_ALIAS 可指定签名；本地默认签名仅作预览。
输出默认位于 android/dist/，默认预览签名位于 android/.local/，均不提交 git。

验证
python3 -m unittest discover -s android/tests -p 'test_*.py' -v
APPLICATION_ID=ai.magpie.android.lab APK_OUTPUT=/absolute/path/lab.apk python3 android/build.py
python3 android/tests/emulator_defaults.py --serial emulator-5554 --apk /absolute/path/lab.apk
模拟器回归只允许 emulator-* 设备，在隔离 lab 包中检查默认 Agents、移除原生头部、显式设置保留、缺失设置恢复和坏文件保护。
python3 android/tests/defaults_device.py --serial emulator-5554
以上独立设置回归使用无网络、无服务的临时测试包，不会停止 Magpie 或修改其数据。
此回归在测试期间关闭模拟器网络并在最后恢复；不会触碰实体手机。
构建工作流检查签名和发布信息，但不会自动验证每个上游核心在设备上的所有运行行为。
node --test android/tests/dsh_page.test.cjs
python3 android/tests/dsh_bridge_device.py --serial emulator-5554
DSH 桥接测试在模拟器临时目录中运行真实 root 文件脚本，覆盖并发修改、传输截断、重试、删除和权限保留，不使用真实 App 数据。

已完成的真实接入验证：Android 14 ARM64，DSH Go 1.5.0 → Magpie → 火山 Agent Plan，真实回复成功，请求识别为 dsh。
未全面验证：真实订阅登录、所有插件、工具调用、多轮会话、长时间锁屏、厂商后台限制。
配置保存在应用私有存储中；卸载/清除数据会移除配置。Android 后台策略仍可能停止服务。

来源及许可
上游：https://github.com/yetone/magpie
官方核心：https://github.com/yetone/magpie-releases
上游 MIT 许可和第三方声明保留在 app/src/main/assets/。
