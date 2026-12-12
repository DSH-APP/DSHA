# #266：无输入焦点的物理屏编辑器

默认 `android_type({text})` 仍只向当前输入焦点写入。无障碍树中可见、可编辑并不表示它就是用户期望的输入目标；不按面积、位置或首个匹配猜选。

当 Compose 等编辑器不提供 `FOCUS_INPUT` 时，先取得新的 `android_get_state`（或桥 `/app/ui/tree`）观察，明确选择其中 `editable=true` 且支持 `set_text` 的非密码节点，再调用：

```json
{"text":"待输入内容","treeId":"观察返回的 treeId","nodeId":"选定编辑器的 nodeId"}
```

这是 `android_type` 的可选成对参数；对应桥为 `/app/ui/input?text=...&treeId=...&nodeId=...`（各值必须 URL 编码，并沿用桥 token、任务身份及目标授权）。只提供一个引用或空引用直接拒绝，不退回当前焦点；`android_node` 的既有必填参数和动作范围不变。

引用沿用现有一次性、30 秒租约，绑定任务 owner、目标窗口及无障碍服务代次。执行前刷新并核对节点语义身份、支持动作、可编辑性、密码标记与目标区域，派发前仍须通过请求取消/撤权围栏。失效引用须重新观察，不自动重放；文本动作被接受只返回 `actionAccepted:true`、`effectVerified:false`，业务效果须观察确认。

新显式输入路径拒绝密码节点。这不代表本次已审计或修复所有历史物理屏输入入口的密码策略；虚拟屏编辑器契约也不在本次变更范围。

## 验证范围

Robolectric 夹具模拟「可编辑且提供 set_text，但 findFocus 返回 null」，验证显式选定节点与原焦点路径、引用复用/部分引用、owner/窗口/语义变化、撤权、缺少动作、密码及非编辑节点。夹具不是 Local Dream 或 Compose 真机验收，不据此声称所有 ROM、Compose 版本或虚拟屏兼容。MCP 测试另行验证工具 schema 与实际桥 URL 参数传递；不把协议通过等同于真机输入成功。
