# 热点回调使界面测试持有旧视图

2026-12-12 在 `e7f38dca7` 的 Robolectric 测试中复现。实车亮暗行为仍需单独验证。

## 现象

外观模式已经保存，取消弹窗后自动外观说明却不可见。紧凑首页滚动后也可能读不到胎压图的可见区域。同一提交重跑可能通过。

## 触发条件和根因

`CoPlayActivity.onResume` 会尝试启动热点。`ConnectionSetupController` 把进度和完成回调投递到主线程，触发 `render()`。测试在这之前取得的页面或滚动容器可能已被替换。此时对旧视图查询 `isShown` 或 `getGlobalVisibleRect` 会失败。

## 避坑做法

检查外观和布局时，在 `controller.setup()` 前调用 `CarHotspotSettings.setEnabled(context, false)`。保留保存、取消、滚动和可见性断言。涉及热点启动的行为由 `CarHotspotLaunchFlowTest` 覆盖。需要验证重新渲染时，从当前窗口重新取得视图。

## 证据

在测试中暂缓 `prepareHotspot` 的完成回调，分别在取消弹窗后和首页第二次布局前释放。两次失败时旧视图的 `isAttachedToWindow` 均为 false。只关闭自动热点后，两个视图保持挂载，原断言通过。历史 CI 日志没有记录每次回调顺序。

- [亮暗设置同一提交的两次运行](https://github.com/jianyun8023/coplay-ecarx/actions/runs/47456188901)
- [紧凑首页同一提交的两次运行](https://github.com/jianyun8023/coplay-ecarx/actions/runs/48341411800)

## 变更记录

2026-12-12 确认触发条件并隔离无关的热点启动。
