# 预览更新验证记录

> [v0.2.5 验收记录](v0.2.5-acceptance.md) · v0.2.4 历史状态：2026-12-13 用户确认本机真机验收基本完成，兼容分支（API 101、Android 12／13 旧输入路径）仍未验证。详见[发布与验收状态](v0.2.4-acceptance.md)。下文保留历史测试及当时的未测范围，不代表当前逐项工具取证全部通过。

本文记录预览更新当时的实现与验证结果，不代表当前工作树或后续构建已重新验收。该轮未重启 SystemUI；后续重启加载的记录见[稳定性验证记录](stability-validation.md)。

## 当时的实现范围

- Ruin 头像随应用打包，来源为 https://github.com/Ru1n9527.png?size=160（GitHub 返回 JPEG）。
- 读取 SystemUI 的 `navigation_home_handle_width` 和两倍 `navigation_handle_radius`，按比例映射到预览区域。资源不可用时，明确提示使用 AOSP 108dp × 4dp 示意尺寸。
- 横纵尺寸独立计算；预览使用圆角端点，并限制几何范围、裁剪越界内容。
- 拖动滑块时，临时值立即更新预览；松手后才保存。
- 此轮预览改动未改变已有配置键、默认值、范围、Hook 代码、包标识或迁移行为。

## 自动化验证

当时的 `testDebugUnitTest` 和 `assembleDebug` 均成功。共通过 11 项测试：5 项横向跟手测试、6 项几何测试，覆盖极端偏移/缩放及无效输入。

## 真机冒烟测试

在 Redmi K50（`rubens`）/ `OS2.0.5.0.ULNCNXM` 上覆盖安装 debug APK：

- 设置页正常打开，显示已连接 LSPosed API 102。
- 成功读取 SystemUI 尺寸资源，未显示回退提示。
- 将「默认」状态（`NORMAL`）的 X/Y 缩放从 100% 改为 200%，操作预览拖动后恢复至 100%；设置页保持响应。
- 抽样读取的 crash 缓冲区未发现 HyperNavBar 崩溃。

## 验证边界

这只是有限的冒烟测试，不是全面验收。该轮没有独立验证连续动画帧、所有状态与极端偏移组合、「关于」页视觉效果，也未验证新 SystemUI 进程是否加载了重新构建的 APK。

该轮未重启 SystemUI 或手机，未创建正式 Release。不要将其结果推广到 API 101、其他 ROM 或后续 APK。
