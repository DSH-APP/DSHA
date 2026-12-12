# 备份导出的无手机故障回归

本组测试运行在 Robolectric SDK 34，不需要手机、不访问用户备份，也不修改生产实现。

## 流包装与资源释放

`DocumentStreamsFaultTest` 直接调用生产 `DocumentStreams.input/output`，用真实
ContentResolver、隔离 ContentProvider 和临时文件覆盖以下行为：

- 正常读写、EOF、重复关闭以及描述符释放。
- 空描述符、打开时权限撤销、打开前取消、Provider 主动取消。
- 打开阶段阻塞时通过同进程 CancellationSignal 取消。
- 读取阻塞时取消，普通读写 IOException、flush/close 失败。
- 关闭后同步确认取消回调已注销，避免后台关闭尚未执行导致误判。

ContentResolver 会重建 Provider 返回的 AssetFileDescriptor，因此用描述符子类重写
流创建方法会失去故障注入。流级故障用方法级 Robolectric shadow 替换
`createInputStream/createOutputStream` 返回的流；其余分发、生产包装和描述符关闭
保持真实执行。正常读写正控不使用该 shadow。

## 导出复制与读回校验

`NativeBackupExportFaultTest` 通过反射调用生产 `NativeBackupJobs.copyToDocument`，
仅把文件系统替换为现有 JvmBackupFileSystem 夹具。真实执行封装、复制、摘要与结果分类：

- 完整写入、目标摘要与解封装后的原始载荷逐字节一致。
- 目标读回为空、截断或篡改，必须抛出 DESTINATION_CHECKSUM。
- 无法回读或读取权限撤销，结果必须明确为未验证；取消不能降级为未验证。
- flush/close 失败、写入权限撤销，不能返回已验证复制结果。
- 名称不符、非空目标和已登记备份拒绝写入，原目标内容保留。
- 每条路径保留私有源、清理临时封装和校验载荷、释放已打开的目标描述符；不删除目标。

只有 flush/close 两个导出用例使用流创建 shadow，其余用例使用真实文件描述符流。
本组验证复制阶段的返回值和异常，不把它等同于完整备份作业的 FINISHED 状态验收。

## 运行与边界

在已准备固定输入的标准开发环境中运行：

```sh
./gradlew :app:testStandardDebugUnitTest \
  --tests '*DocumentStreamsFaultTest' \
  --tests '*NativeBackupExportFaultTest' \
  -Pdsha.sourceOnlyTests=true -Pdsha.unsignedPackage=true
```

本组共 25 项。相邻回归包括 BackupDirectoryTargetTest、BackupDownloadsPublicationTest、
VerifiedBackupCopyTest、PortableBackupEnvelopeTest、OneClickBackupTest 和
OneClickBackupLifecycleTest。应以当前 JUnit XML 和实际退出码确认运行结果。

故障流是受控模拟，不代表真实磁盘 ENOSPC/EIO。真实远端 SAF Provider、跨进程 Binder
取消、Provider 进程死亡、系统权限模型及云盘行为仍需独立设备验收。
