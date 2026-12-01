# 通知中转任务移除与网页保留

通知通过 `AppEntryRouterActivity` 的独立任务决定返回网页或主页面，路由完成后调用 `finishAndRemoveTask()` 清理中转任务。旧 `HarnessService.onTaskRemoved(rootIntent)` 无条件退役应用级 `BrowserPageKeeper`，会将本应保留的网页销毁。

现在仅当根 Intent 的完整组件名精确等于本安装包的 `AppEntryRouterActivity` 时跳过页面退役，并记录固定摘要 `APP_ENTRY_TASK_REMOVED KEEP_PAGE`。不按 action、extra、类名后缀或包名前缀豁免。其他来源，包括主任务、空根 Intent、无组件 Intent 和同类名的其他包，保持原退役与销毁行为；仍调用系统父类回调。

本修复不重建或重新导航网页、不改变业务任务、不重放聊天或工具操作，也不修改停止、备份、代次变化和 renderer 退出时的退役规则。关联 [#288](https://github.com/DSH-APP/DSHA/issues/288) 和 [#283](https://github.com/DSH-APP/DSHA/issues/283)，不据此关闭全部白屏问题。

回归调用真实 service 回调和既有 keeper 页面夹具。RED：21项中附着/摘挂页面的两项新正控失败，其余19项通过；GREEN：keeper21与页面生命周期14，共35项通过，无失败、错误或跳过。真实 Android 任务回调、ROM renderer 异常和设备视觉行为仍需对应 APK 验收。

`HarnessService.java` 属于既有选择性 launcherInputs，因此使用完整生成器更新该源码摘要与 runtimeId，固定输入和其他 launcher 字节不变。runtimeId不代表APK全字节身份；后续验收仍需绑定源码、APK SHA256与证书。
