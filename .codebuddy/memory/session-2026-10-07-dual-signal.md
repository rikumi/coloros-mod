# 2026-10-07 会话迁移记录：双排信号与相关功能

来源：Lody session，2026-10-07 13:22—14:17。

## 会话目标与已完成内容

### 1. 移植双排信号功能

- 用户要求：将 `flyme-mod` 的双排信号功能移植到 `coloros-mod`。
- 已对照 Flyme 的 `SignalHooks.java` 与 ColorOS SystemUI 反编译产物重新实现。
- ColorOS 目标链路位于：
  - `com.android.systemui.statusbar.phone.StatusIconContainer`
  - `com.oplus.systemui.statusbar.pipeline.mobile.ui.view.OplusStatusBarMobileViewBinder`
  - `com.oplus.systemui.statusbar.pipeline.mobile.ui.view.OplusModernStatusBarMobileView`
  - `com.oplus.systemui.statusbar.pipeline.mobile.ui.viewmodel.OplusCellularIconViewModelImpl`
- 重点适配了 ColorOS 的状态栏图标测量与布局逻辑，不直接套用 Flyme 的视图结构。
- 双排布局保留两张 SIM 卡的实时信号图标，改为上下两排显示，并处理第二张卡的独立占位问题。
- 新增了“合并双卡信号”设置开关。
- 状态更新、图标颜色和系统信号数据继续由 ColorOS 原生链路提供。

### 2. 密码支持滑动输入的交互调整

- 用户要求：开启密码滑动输入时，仅当手指第一次滑出当前按键后才缩小所有按键；原地完成点击不缩小。
- 已调整为：
  - 手指按下时保持按键原始尺寸；
  - 首次滑出当前按键后才触发整体缩小；
  - 原地点击不触发缩小；
  - 松手后恢复原始尺寸。

### 3. APK 构建与发送

- Debug APK 已构建通过。
- 已执行 APK 签名校验。
- 已通过 Lody 文件发送工具发送：`app-debug.apk`。
- 当时发送的 APK 大小约为 12.2 MB。
- 设备上的实际视觉效果仍需由用户验证；未擅自重启设备或重载 SystemUI。

## 后续未完成需求

### Wi-Fi、蓝牙与播放控制折叠

用户随后要求移植 Flyme 的“Wi-Fi 和蓝牙卡片吞并同一行未在播放的播放控制”功能，但要求重新实现 ColorOS 行为：

- ColorOS 分离控制中心中，Wi-Fi 和蓝牙是两个独立磁贴；
- 只有当 Wi-Fi 与蓝牙上下相邻，并且它们整体左右与播放控制相邻时，才执行折叠判断；
- 需要参考但不能直接复制 Flyme 的 `FoldIdleMediaHooks.java`；
- ColorOS 相关布局实现位于：
  - `com.oplus.systemui.plugins.qs.customize.component.OplusQSTilesComponent`
  - `com.oplus.systemui.plugins.qs.customize.component.OplusQSLeftBTilesComponent`
  - `com.oplus.systemui.qs.base.widget.recyclerview.StaggeredPagerLayoutManager`
  - `com.oplus.systemui.plugins.qs.customize.view.viewholder.EditableMediaViewHolder`

## 当前工程状态注意事项

- 当前工作区可能包含用户已有改动，继续工作前必须先检查 `git status`。
- 不能使用破坏性 Git 操作覆盖未提交改动。
- SystemUI 逆向分析必须优先使用 `../android-app-mods` 的反编译产物和工具链。
- 项目规则禁止未经用户同意重启设备、重载 `system_server`，以及通过 `adb push` 修改设备文件。
