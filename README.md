# 不玩手机

本机娱乐使用与学习交替管理。到额进入三科共 6 题的练习。每次答错追加 2 题并订正原题，达到 100 题立即进入休息。完整通过或休息到期后恢复一段额度。

当前交付是 0.3.1-preview Android 原生内测应用、共享页面和本机预览。春日绿界面覆盖首页、练习、休息、家长中心和本机记录，提供可安装的调试 APK。三端正式发布条件仍未完成。uni-app x 的 HBuilderX 整包编译、iOS 与 HarmonyOS 原生协调器、正式内容审校和品牌真机兼容验收仍待完成。

## 时间设置

家长中心的「时间设置」支持分别设置每段娱乐和每次休息。两项均为 1–120 的整数分钟，默认娱乐 20 分钟、休息 60 分钟。验证家长密码并保存后，下次开启守护时生效。

受管应用共享实际使用额度，锁屏暂停娱乐计量。休息按经过时间计算，到期按本次设置发放一段娱乐额度。升级已有安装时，原设置和正在进行的计时会保留。

## 恢复码

新恢复码由 10 位随机字母和数字组成，输入时大小写均可。已有用户可在「家长中心 → 恢复码 → 更换恢复码」验证家长密码后换码。升级保留原恢复码，重设密码或主动换码后旧码失效。

## 工程组成

| 目录 | 内容 |
| --- | --- |
| `app/` | uni-app x 页面、家长入口和 UTS 原生桥接 |
| `native/android/core/` | Kotlin 判题、SQLite 事务、规则状态机、家长验证、幂等与策略操作日志 |
| `native/android/guard/` | UsageEvents 计量、前台服务、无障碍遮罩、Android Keystore 存储 |
| `native/android/harness/` | 可安装的原生界面内测 App，正式发布构建被阻止 |
| `native/android/test-target/` | 不访问网络或个人数据的计时测试甲、乙 |
| `native/android/preview-server/` | 本机 JVM 内核服务，系统管控明确标为模拟 |
| `preview/` | 直接加载同一份共享页面的 Vue 开发预览 |
| `content/development/` | 864 道开发测试题，全部待人工审校，不得用于正式发行 |
| `tools/` | 内容检查、原生同步和模拟器回归工具 |
| `docs/` | 已确认的需求、架构、详细设计、验收向量和当前验证报告 |

## 本地验证

本次验证环境为 Node 24.18.1、JDK 17、Gradle 8.13、Android SDK 36。配置 `JAVA_HOME`，并通过 `ANDROID_HOME` 或 `native/android/local.properties` 指定 SDK。机器专用路径和开发凭据不得提交。

在仓库根目录执行。

```sh
npm ci
npm run content:check
npm run test:tools
npm run build:preview
native/android/gradlew -p native/android :core:test :guard:lintDebug :harness:lintDebug :harness:assembleDebug :test-target:assembleDebug
```

APK 输出在 `native/android/harness/build/outputs/apk/debug/harness-debug.apk`。测试目标的两个 APK 位于 `native/android/test-target/build/outputs/apk/one/debug/` 和 `two/debug/`。只安装在已经授权的测试设备上。

`gradle-wrapper.jar` 和依赖锁文件已随工程提交。`.toolchains/` 是本机复用的工具缓存，不属于源码交付。

## 页面预览

先启动原生业务内核。

```sh
native/android/gradlew -p native/android :preview-server:installDist
native/android/preview-server/build/install/preview-server/bin/preview-server "$PWD"
```

在另一个终端启动页面。

```sh
npm run dev
```

打开 `http://127.0.0.1:4173`。预览数据位于 `.runtime/preview/`，只在本机保存。预览面板的额度耗尽、休息到期按钮是测试事件，不是设备应用使用量。页面通过本机 Kotlin 服务判题，页面计时器不发放额度、不作最终判定。

## uni-app x 原生接入

执行 `npm run native:sync`，将 `native/android/` 中的规范源文件复制到 UTS 插件的生成目录，然后使用 HBuilderX 打开 `app/`。生成目录不得手工维护。`manifest.json` 中的 DCloud AppID 尚未配置，HBuilderX/UTS 整包编译未通过验收，浏览器预览成功不能代表 UTS 编译成功。

iOS 和 HarmonyOS 插件目前返回 `CORE_CAPABILITY_UNVERIFIED`，界面会阻止开启管控。它们是明确的未完成入口，不是伪造的控制实现。

## 模拟器和真机

模拟器回归先行，真机只运行事先准备好的短时关键检查。不得一边在真机调试代码，一边占用用户手机等待构建或下载。

安装三个调试 APK 后可以运行。

```sh
python3 tools/device/emulator_regression.py --serial emulator-5556
```

脚本仅接受实际 Android 模拟器，操作本工程的三个测试包，测试使用量、锁屏、强停恢复、授权撤销与恢复、两个应用遮罩、订正、整卷完成、题量上限、休息与重启。它会为测试 App 配置模拟器权限，部分规则测试通过明确标识的调试阈值事件进入试卷。测试结果不会当作真机或自然计时结果。

工具默认使用 `.toolchains/android-sdk/platform-tools/adb`；自备工具链可通过 `BYEPHONE_ADB` 指定路径。测试密码与恢复码仅存于 `.runtime/device-qa/`，权限为 0600，不打印、不提交。调试 RPC 仅在原生 harness 的 debug 源集中，使用系统 DUMP 权限限制调用者，不进入产品插件。

不要使用 `uiautomator dump` 检查无障碍遮罩。本机模拟器上该命令会暂时关闭其他无障碍服务。遮罩验收使用系统窗口与截图，权限开启的界面可以单独检查。

## 发布边界

- 普通 Android 无法保证抵抗系统强行停止、卸载或撤销授权。再次打开后保留原周期和用量，并显示缺失权限；不会偷偷重新启用无障碍权限。
- 系统策略请求被接受、观察到遮罩、品牌真机验证是不同证据。`restrictionStatus` 和 `verificationLevel` 独立返回，未观察到的限制不冒充已生效。
- 休息使用单调时钟；重启后没有可信时间锚点时进入 `CLOCK_UNTRUSTED`，由家长处理，不自动赠送或重罚一小时。
- 设备所有者增强模式、多窗口/画中画、厂商省电策略、各平台分发资格、内容包的生产更新接入和升级迁移均未完成发布验收。
- 内容工具已具备结构校验和签名/篡改检测，当前 App 使用内置开发题库；正式下载、激活、回滚和内容审校仍未完成。

0.3.0-preview 在 Android 16 模拟器和 vivo V2241A 真机通过了娱乐 1 分钟、休息 1 分钟的自然计时。真机观察到到额遮罩、系统桌面可达，以及休息到期后原应用恢复计时。见 [分钟设置验收记录](docs/validation/android-16-minute-settings.json)。

早期版本通过 Android 13、16 模拟器各 22 项回归和 vivo Android 16 真机 13 项短时检查。其中早期真机阈值由调试入口注入。

0.2.0-preview 新界面已通过 Android 13、16 各 18 项 UI 交互和 22 项设备回归，另有首次配置、浏览器与大字号检查。设计参考与四页实际截图见 [春日绿界面](docs/design/README.md)。

详细证据与剩余工作见 [开发验证报告](docs/开发验证报告.md)。需求基线见 [设计文档入口](docs/README.md)。
