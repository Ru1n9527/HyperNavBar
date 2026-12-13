<h1 align="center">HyperNavBar</h1>

<p align="center">
  <strong>只做小白条。</strong><br>
  为 MIUI / HyperOS 定制小白条的外观与动画，让它跟上你的手势。
</p>

<p align="center">横向跟手 · 三态动画 · 交互预览 · 沉浸式手势栏</p>

<p align="center">
  <a href="#兼容说明"><img src="https://img.shields.io/badge/Android-12%2B-3DDC84?style=for-the-badge&amp;logo=android&amp;logoColor=white" alt="最低安装版本：Android 12"></a>
  <a href="#兼容说明"><img src="https://img.shields.io/badge/MIUI-HyperOS-FF6900?style=for-the-badge" alt="适配目标：MIUI / HyperOS"></a>
  <a href="#兼容说明"><img src="https://img.shields.io/badge/libxposed-API%20102-8B5CF6?style=for-the-badge" alt="基于现代 libxposed API 102"></a>
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-AGPL--3.0-2563EB?style=for-the-badge" alt="许可证：GNU AGPL-3.0"></a>
  <a href="https://github.com/KANGKKKKKKK/HyperNavBar/stargazers"><img src="https://img.shields.io/github/stars/KANGKKKKKKK/HyperNavBar?style=for-the-badge&amp;label=Stars&amp;color=EAB308" alt="GitHub Star 数"></a>
</p>

<p align="center">
  <a href="#功能亮点">功能亮点</a> ·
  <a href="#安装与启用"><strong>安装与启用</strong></a> ·
  <a href="#日常配置">日常配置</a> ·
  <a href="#兼容说明">兼容说明</a> ·
  <a href="#开发与构建">源码构建</a> ·
  <a href="https://github.com/KANGKKKKKKK/HyperNavBar/issues">问题反馈</a>
</p>

---

## 功能亮点

HyperNavBar 是面向 MIUI / HyperOS 全面屏手势的 LSPosed 模块，专注小白条体验，不包含 MIUI Extra 的其他系统修改。

| 功能 | 可以做什么 |
| --- | --- |
| **横向跟手** | 从底部手势栏左右滑动，小白条随手指移动，松手后回位。可独立开关，不拦截系统导航手势。 |
| **三组独立状态** | 分别设置「默认」「按下」「桌面」的透明程度、长度、粗细、横纵偏移，以及透明度 / 模糊、缩放、位移动画的时长。 |
| **交互预览** | 在首页体验按下、左右拖动与上滑「桌面」演示；状态设置页同步预览外观变化，支持滑块与精确数字输入。 |
| **沉浸与材质** | 可取消手势栏占位，或启用系统高级材质的模糊效果；桌面状态可单独改用透明度调整。 |
| **配置管理** | 备份、恢复 JSON 配置，迁移旧模块的小白条设置；集中管理桌面图标显示与系统界面重启。 |

## 安装与启用

1. **安装 APK。** 从 [Releases](https://github.com/KANGKKKKKKK/HyperNavBar/releases/latest) 下载 `HyperNavBar-*.apk`，不要选 `Source code`；也可按下方[源码构建](#开发与构建)说明自行构建。更新同包名应用时，需要保持签名一致。
2. **在 LSPosed 中启用。** 使用支持[现代 libxposed API](#兼容说明)的框架，启用 HyperNavBar，确认固定作用域为「系统界面」`com.android.systemui`。
3. **打开小白条增强。** 重新打开应用，确认框架已连接，再打开「启用小白条增强」。总开关默认关闭，横向跟手默认开启。
4. **重启并开始调整。** 在「模块管理」中重启系统界面，或直接重启手机。随后进入「状态与动画」，分别调整三组状态。

从 MIUI Extra / MIUINavBar 迁移时，先在旧模块导出 JSON，再停用其小白条功能或相应作用域。应用可以并存安装，但**不要让多个小白条模块同时作用于 SystemUI**。

## 日常配置

- **首页**：开关横向跟手、沉浸式手势栏和模糊材质。启用增强后，在预览区按住模拟「按下」，左右拖动体验跟手，上滑松手模拟「桌面」，随后自动回到「默认」。预览不会触发真实系统导航，也不会改变配置。
- **状态与动画**：调整外观和过渡时长。拖动滑块时立即更新预览，松手后保存；点按条目可输入精确数值。配置的毫秒数直接作为动画时长，返回默认态不再暗中乘二；预览与 Hook 共用时长和曲线策略。
- **辅助操作**：首页提供「演示按下／演示桌面／复位预览」按钮，支持键盘和无障碍操作。启用模糊时会注明预览仅演示透明度，不模拟 ROM 的真实模糊材质。
- **模块管理**：备份与恢复配置、隐藏桌面图标、重启系统界面，以及查看项目信息。

关闭总开关会实时恢复已由模块染色的小白条颜色，后续颜色刷新不再重新染色；这不等于完整卸载所有 Hook。**初次启用总开关、完整停用增强或切换沉浸式手势栏后，仍请重启系统界面。** 框架未连接时，设置仅供查看，不能保存、备份或恢复；本地旧值不会自动覆盖框架配置。

### 备份与迁移

在「模块管理 → 备份配置 / 恢复配置」中操作。HyperNavBar 备份可完整恢复小白条设置，也支持导入 MIUI Extra / MIUINavBar 兼容备份中的小白条配置。

<details>
<summary>备份格式与导入规则</summary>

- 文件须为 UTF-8 编码的 `.json`，大小不超过 **256 KiB**；备份和恢复均需连接框架。
- **HyperNavBar 快照**包含全部 29 项小白条设置及默认值，恢复时完整覆盖这些设置。
- **兼容的旧版数组备份**只覆盖文件中提供的小白条字段，未提供的设置保持不变。
- 两种格式都不导入「隐藏桌面图标」，新快照也不导出该选项；其他不相关配置不会被清空。
- 导入前校验整个文档；可识别字段的类型或范围不合法时，拒绝整份导入。

</details>

## 兼容说明

桌面状态按当前默认 HOME 应用识别，并在顶层活动或解锁通知时重新解析；识别第三方桌面不表示该桌面实现旧版模糊互通协议。跨应用配置广播只触发读取框架存储，旧桌面模糊广播仅是未认证的视觉提示。

| 项目 | 要求与说明 |
| --- | --- |
| 系统 | Android 12 及以上，且使用兼容的 MIUI / HyperOS SystemUI。最低安装版本不等于 ROM 适配范围，本项目不是通用 Android ROM 模块。 |
| 框架 | 以现代 **libxposed API 102** 编译，最低声明支持现代 API 101；API 101、Android 12／13 旧输入路径尚未实测，**不支持 legacy Xposed**。 |
| 导航与桌面 | 仅增强主屏的全面屏手势；副屏／虚拟屏导航栏保持原样，切换三键导航时不覆盖系统栏高度。「桌面」状态按当前默认 HOME 应用识别；第三方桌面的旧版模糊互通仍取决于其实现，不保证同等效果。 |
| 沉浸与模糊 | 去占位和模糊材质仅在设备默认朝向（rotation 0）启用。模糊需 ROM 支持并开启高级材质，不可用或应用失败时回退到透明度；沉浸可能影响部分应用布局。 |

横向跟手本身不会扩大手势栏占位；本项目也未移植上游会扩大导航栏的实验性增强模式。

<details>
<summary>框架连接、Root 授权与预览效果</summary>

- **连接不等于加载。** 「框架已连接」表示设置应用连接到了框架服务。安装或更新模块后，仍需重启系统界面，让新进程加载当前 APK。
- **Root 用于重启按钮。** 小白条 Hook 由 LSPosed 加载，不依赖给 HyperNavBar 应用单独授予 Root。当前状态卡会在框架连接且 API 满足要求后检测 Root，可能弹出授权请求；未授权时可自行重启手机。
- **预览是效果演示。** 预览按 SystemUI 尺寸资源缩放；读取失败时提示使用 AOSP 108 dp × 4 dp 示意尺寸。预览不代表模块已在系统界面中生效。

</details>

当前正式版本为 [v0.2.4](https://github.com/KANGKKKKKKK/HyperNavBar/releases/tag/v0.2.4)。2026-12-13，用户确认 Redmi K50 / HyperOS 2 / Android 14 / LSPosed API 102 上的真机验收基本完成，兼容分支除外。此状态属于用户验证，不等于工具已逐项留存完整矩阵证据；API 101、Android 12／13 旧输入路径仍未验证，也不推广到其他 ROM 或后续 APK。详见[当前发布与验收状态](docs/v0.2.4-acceptance.md)；[预览验证](docs/preview-validation.md)、[历史稳定性验证](docs/stability-validation.md)及[审查修复验证](docs/review-validation.md)保留各轮历史范围。

## 开发与构建

本项目独立维护 [api102 分支](https://github.com/KANGKKKKKKK/HyperNavBar/tree/api102)，不自动同步上游。安装包名为 `io.github.kangkkkkkkk.hypernavbar`，源码命名空间沿用上游。

<details>
<summary>构建 APK、运行测试与配置签名</summary>

准备 JDK 21、Android SDK **37.2** 和 Build Tools **37.0.0**。仓库自带 Gradle **9.6.0** Wrapper，首次构建需要下载工具与依赖。在仓库根目录运行：

```sh
# 单元测试与 Debug APK
sh ./gradlew :app:testDebugUnitTest :app:assembleDebug

# Release 构建类型；签名规则见下方
sh ./gradlew :app:assembleRelease
```

APK 输出目录为 `app/build/outputs/apk/`。版本号可用 `-PversionCode`、`-PversionName` 或环境变量 `VERSION_CODE`、`VERSION_NAME` 覆盖，Gradle 项目属性优先。

Release 签名可在本地 `local.properties` 或环境变量中配置，本地属性优先：

| 字段 | 用途 |
| --- | --- |
| `STORE_FILE` | PKCS12 密钥库路径 |
| `STORE_PASSWORD` | 密钥库密码 |
| `KEY_ALIAS` | 签名密钥别名 |
| `KEY_PASSWORD` | 密钥密码，兼容旧名 `KEY_PWD` |

Release APK/AAB 必须配置完整签名；未配置或仅配置部分字段时，产物任务会失败，不再隐式使用 debug 签名。Debug 构建、单元测试和 lint 不需要正式签名。仅用于本地或 CI 的压缩测试包，可以显式运行：

```sh
sh ./gradlew :app:assembleRelease -PallowDebugReleaseSigning=true
```

该开关只在签名字段全部缺省时允许 debug 签名，不会绕过不完整的正式签名配置。**此测试包不是正式发布包**，不能覆盖不同签名的已安装版本。

`Quality (CI test packages only)` 工作流运行 JVM 测试、lint、R8 构建和成品检查；报告及明确标注的测试包作为 Actions 产物保存，不自动发布 Release。正式发布前还须用对应版本号和固定证书检查成品：

```sh
python3 scripts/check_apk.py app/build/outputs/apk/release/app-release.apk \
  --application-id io.github.kangkkkkkkk.hypernavbar \
  --version-code 6 --version-name 0.2.4 --min-sdk 31 --target-sdk 35 \
  --expected-cert-sha256 0b656bfc9e415b6d78453bdee30db17ab64d6cdcb9a4329393f5dd7ac6639c39
```

版本参数应替换为本次拟发布版本；脚本需要 Android SDK 的 `aapt2`、`dexdump` 和 `apksigner`（可用 `--sdk-root` 指定 SDK）。不传证书参数仅代表测试包验签，不证明正式证书一致。请保持后续更新使用同一密钥，不要将签名凭据提交到仓库。

</details>

反馈问题请前往 [Issues](https://github.com/KANGKKKKKKK/HyperNavBar/issues)，附上设备型号、Android / ROM 版本、框架与 API 版本、模块版本和复现步骤；分享日志或截图前请移除个人信息。提交修复时，请一并说明验证方式与兼容范围。

## 来源与致谢

HyperNavBar 基于 [NotWayOut 的 MIUINavBar](https://github.com/NotWayOut/MIUINavBar-by-MIUI-Extra) 独立维护，小白条实现源自 [Art-Chen 的 MIUI Extra](https://github.com/Art-Chen/MIUI-Extra-YukiAPI)。

- **[Ruin](https://github.com/KANGKKKKKKK)** — HyperNavBar 的当前维护者。
- **[NotWayOut](https://github.com/NotWayOut)** — 提取小白条功能，并迁移至 libxposed 和 miuix。
- **[Art-Chen](https://github.com/Art-Chen)** — 小白条动画、跟手效果与沉浸式手势栏的原始实现作者。[支持原作者](https://afdian.com/a/art_chen)。

感谢 [libxposed](https://github.com/libxposed)、[LSPosed](https://github.com/LSPosed/LSPosed)、[miuix](https://github.com/compose-miuix-ui/miuix)、[YukiHookAPI](https://github.com/HighCapable/YukiHookAPI)、[XiaomiHelper](https://github.com/HowieHChen/XiaomiHelper) 与 [AOSP](https://source.android.com/)。

## 许可证

沿用上游的 [GNU AGPL-3.0 许可证](LICENSE)。修改和分发时，请保留相关署名与许可，并按许可证提供对应源码。
