# 通知中转任务与网页退役修复计划

目标：通知入口中转页自删独立任务时保留已存活的保活网页；用户真实移除任务或来源不明时保持现有退役行为。

依据：当前main cf2a6a9的AppEntryRouterActivity.onCreate在路由后调用finishAndRemoveTask；HarnessService.onTaskRemoved不区分rootIntent就退役BrowserPageKeeper。关联官方#288/#283；报告中的ROM renderer崩溃、半残宿主、网页重建属于不同后续范围，不在本补丁中声称全部修复。

方案：在现有service回调检查rootIntent的完整ComponentName，只对本应用已知AppEntryRouterActivity中转任务跳过keeper退役；仍调用super。其他来源含空Intent/空component/同类名不同包保持原行为。相比取消所有任务退役，此方案保留真实划卡片语义；相比改变中转路由或刷新网页，不重放现有页面/业务任务。

文件：app/src/main/java/com/deepseekharness/app/HarnessService.java；app/src/test/java/com/deepseekharness/app/ui/BrowserPageKeeperTest.java；app/src/main/assets/runtime-descriptor.json及本说明。

- [x] 在已有keeper真实页面夹具中调用实际service.onTaskRemoved，覆盖附着和摘挂网页的中转任务移除，两项先失败。
- [x] 覆盖真实Main任务、null root、隐式Intent、同类名不同包，保持退役与销毁一次。
- [x] 只实现精确本应用component判据，不按action/extras/包名前缀豁免。
- [x] 运行BrowserPageKeeperTest与既有WebBackgroundPageLifecycleTest；35项通过，正常页面不导航、不销毁，错误来源保持保守处理。
- [ ] 使用完整生成器更新并核验HarnessService对应选择性描述符，检查格式/契约/说明；完整diff独立审查后提交Draft PR。
- [ ] 设备验收另记：通知入口反复返回、真实划卡片、活页面输入保留；源码回调测试不等于Android框架实际回调或ROM白屏根因均已解决。

既有长期路线已获用户“去干活吧”执行授权，本任务按原仓库边界实现最小修复，不发起扩展功能或整页生命周期重构。
