# Issue286 实体屏 Core 启动诊断实施计划

> 执行方式：本会话顺序实施、云端运行项目代码；提交前独立逐行审查。不安装 APK、不改变设备授权。

**Goal:** 启动失败回执能说明所选通道、失败阶段与安全分类，日志保留相同摘要，避免通用 UNKNOWN 覆盖唯一线索。

**Architecture:** 在现有 PhysicalScreenManager 内集中整理启动回执。只有固定阶段/通道/经过白名单的错误码进入新诊断字段与日志；原始输出、异常消息、握手 token 和 Core 身份均不记录。持久诊断使用有界后台队列，不让日志磁盘等待进入管理器锁；UNKNOWN、禁止自动重放和当前生命周期语义保持。

**Tech Stack:** Java 17、Robolectric、GitHub Actions 定向源码测试、官方 Java 格式工具。

## 基线与范围

官方 DSH-APP/DSHA main：cf2a6a9ca4230ca190afcb439cb2b26e18259c32。独立克隆用于本 issue；不混入 Root-01 的 integration/sprout 提交，不修改旧共享工作树。

## 单项交付

- [x] 核对 #286 现场报告与全部现有启动分支，确认 channel 仅在握手后赋值、lastError 被 unknown 覆盖、没有启动结果日志。
- [x] 在 PhysicalScreenManagerTest 加入未知启动、握手缺失、异常、probe失败和敏感输出反例；通过分支定向 CI 执行有效 RED。
- [x] 核对 RED 为实际断言失败，不能将下载/编译/环境错误算缺陷复现。
- [x] 在 PhysicalScreenManager 补通道、阶段、安全诊断和有界日志；无权限或未派发异常不能伪称执行未知，派发后不降为可重试。
- [x] 全类 GREEN；增加成功只记一次、恶意错误码不泄密及现有动作不重放验证；完成官方格式化。
- [ ] 最终提交的相关宿主/契约与文档检查。
- [ ] 全 diff 独立审查，修完再审；提交指向官方 main 的 PR，正文引用 #286，不自动关闭整条 issue。

## 不作出的结论

本项仅修复可观测性，不证明 OPPO/Android16 启动兼容，也不因没有 MediaProjection 会话而断定缺少授权。实际 Core 失败原因仍需新诊断和绑定具体版本的真机证据。保持 UNKNOWN 时不能自动重试或换通道。

## 阶段证据

- RED：ac7b6d6，[46392074299](https://github.com/lzh2034855417-beep/DSHA/actions/runs/46392074299)，12 项中新增 5 项预期断言失败，0 errors/skips。
- 867b9c3 的首次修复运行在描述符核验处停止，尚未执行测试，不作为 GREEN。
- 40ebe51，[46393287457](https://github.com/lzh2034855417-beep/DSHA/actions/runs/46393287457)，官方格式与描述符生成任务成功；两份 Java 与工作区字节一致，描述符仅改变 PhysicalScreenManager 摘要及对应 runtimeId，输入资产保持。
- 同一 40ebe51 运行的源码模式定向单测 13 项，0 failures/errors/skips。最终交付只再同步生成描述符、更新文档并移除一次性取证 workflow，不改变这两份 Java；不把定向结果称为全量发布门禁。
