# CloudArchive

CloudArchive 是 Minecraft 1.20.1 的 Fabric 客户端模组，将本地文件编码为书与笔，存入服务器世界中手动摆放的木桶。使用条件为创造模式、至少 OP 2 级，以及启用 `disableChunkBan` 的 Carpet Igny Addition 目标服务器。文件操作逻辑全部在客户端。

当前提供 `/cloudarchive` 命令，包括目录管理、上传下载、覆盖、移动、删除、合并上传、需确认的镜像同步、校验和部分中断恢复。默认 `N` 打开的只是占位主菜单，尚无文件管理界面。

**当前版本仍处于集成验证阶段。** 存储核心通过模拟存储自检，真实 Minecraft 库存确认、目标服务器规则、大 NBT、密集木桶访问及服务器落盘顺序均未完成实测。初次使用应在可备份的测试世界和无关紧要的文件上验证。

## 阅读顺序

| 读者或问题 | 文档 |
| --- | --- |
| 首次安装、摆桶、绑定、完成一次上传下载 | [用户指南](docs/usage.md) |
| 命令报错、恢复失败、路径或物品被拒绝 | [错误与限制对照](docs/errors.md) |
| 已确认需求、布局公式、能力边界和已知缺口 | [设计约束](docs/design.md) |
| 代码结构、调用关系、线程、网络、磁盘状态和测试 | [开发指南](docs/developer-guide.md) |
| 实现读取器、核对物品和记录字段 | [在线存储格式](docs/online-format.md) |
| 依赖许可证 | [第三方说明](THIRD_PARTY_NOTICES.md) |

文档根据当前仓库源码整理。命令行为以 `ArchiveClientService` 和 `OnlineArchive` 为准。仅供独立调用的辅助类与在线主流程的差异在开发指南中单独说明。

## 构建

使用指定 JDK 21 开发，输出 Java 17 字节码。当前成品内嵌 Windows x86_64 的 Zstandard 原生库，其他系统或架构需要匹配构建。

```powershell
$env:JAVA_HOME = 'C:\applications\Java\jdk-21'
.\gradlew.bat check build
```

安装 `build/libs/cloudarchive-0.1.0.jar`，同时安装 Fabric API 和 MaLiLib。`sources.jar` 为源码包。完整版本清单、启动方法与验证范围见开发指南。

## 数据安全

同一存储区只支持单人写入。不要编辑书页、手动挪动存储物品或让漏斗修改库存。删除、覆盖和镜像没有用户可用的撤销或历史版本。

任务中客户端会占用快捷栏第九格、打开容器并可能执行 OP 传送。遇到失败应保留游戏目录的 `config/cloudarchive` 和下载临时文件，先查阅恢复说明。客户端回读成功不代表服务器已落盘。世界备份和本地任务备份应分别保留。

## 许可证

项目使用 [MIT License](LICENSE)。第三方依赖保留各自许可证。
