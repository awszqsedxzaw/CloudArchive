# CloudArchive

面向 Minecraft 1.20.1、Fabric 和 Yarn 的客户端模组项目。目标是在创造模式和 OP 权限下，用服务端世界中的木桶和书与笔存储本地文件，并通过游戏内文件管理器完成读写、上传和下载。

**代码由 AI 根据 awszqsedxzaw 的需求编写，维护者和提交署名为 awszqsedxzaw。**

## 项目方向

- 提供云端文件管理器，以及带完整性校验的本地上传和云端下载。
- 文件管理、编解码、校验和传输逻辑在客户端实现，防 chunkban 等服务端保护由其他服务端模组承担。
- 目标服务端启用 [Carpet Igny Addition](https://github.com/liuyuexiaoyu1/Carpet-Igny-Addition) 的 `disableChunkBan`。木桶由用户手动摆放，模组不自动放置或扩建。
- 单人访问，通过创造模式提交带原生 NBT 的书与笔，再转移到木桶。不使用普通写书包作为数据上传路径，不添加自定义物品标签。
- 原点 `(0,0,0)` 的木桶保存入口和提交信息，元数据按需扩展到专用元数据桶，数据桶保存纯数据。采用 `8×8×8` 密堆寻址，扩展元数据不搬动已有数据。
- 支持覆盖、删除、重命名、移动、新建目录及断线续传，暂不提供回收站或用户可浏览的历史版本。
- 目录上传默认合并，覆盖同名文件并保留云端额外文件。显式镜像同步才删除目标目录中本地不存在的内容。
- 优先提高有效存储效率，减少不必要的文件复制、临时文件和整库读写。
- 移除 Litematica 格式转换支持，在线上传下载不经过 `.litematic`。
- 文件加密列为未来可能实现的功能。

已确认需求、实现边界与待验证事项见[项目设计](docs/design.md)。真实服务端容量和密集木桶访问仍需验证。

## 实现现状

- 已实现纯客户端可复用的存储基础，包括 `8×8×8` 木桶双向寻址、显式桶角色与槽位分配、1 MiB 独立 Zstandard/RAW 块及 SHA-256 校验。
- 已实现文件树模型的目录创建、覆盖、删除、重命名、移动、合并上传和镜像更新规划。
- 已实现原生书与笔 `pages` NBT 编解码、双根描述提交协调器和带校验的本地续传任务日志。
- 已实现 `OnlineArchive` 服务层，包括初始化、按需分页 B+ 树、显式桶分配、完整文件分块上传、目录合并/镜像、下载校验、任务恢复/取消和回收。底层服务器读写通过 `BookStore` 注入。
- `N` 是打开主界面的默认快捷键。文件管理器界面尚未实现。
- 已增加 Minecraft 客户端绑定、容器同步观察、创造库存提交、容器交换确认、OP 到达/返回和暂存槽恢复适配器，并提供无界面的 `/cloudarchive` 命令。
- 真实服务端联机尚未测试，尤其是指定 PCA 构建对大书 NBT 的包处理、代理限制和密集木桶访问。多区块写入不保证磁盘级原子性。
- 在线设计的最终格式参数仍需实际传输验证，不承诺基于离线成书得到的容量。

无界面命令入口使用 `/cloudarchive bind <x> <y> <z>` 绑定当前服务器中手动放置的木桶原点，之后可用 `init <barrel-count>` 初始化空存储区。其他操作包括 `ls`、`mkdir`、`rename`、`move`、`delete`、`upload`、`plan`、`mirror`、`download`、`verify`、`include`、`tasks`、`resume`、`cancel` 和 `reclaim`。镜像操作需先生成计划，再传入计划显示的确认令牌。

## 构建与测试

使用现有 JDK 21 开发，输出 Java 17 字节码。PowerShell 示例采用本机路径。

```powershell
$env:JAVA_HOME = 'C:\applications\Java\jdk-21'
.\gradlew.bat build
# 存储服务、提交恢复、目录操作和分页索引自检
.\gradlew.bat verifyStorageCore
```

`check` 运行存储服务、分页索引、目录操作、断线恢复和回收自检。模组产物为 `build\libs\cloudarchive-0.1.0.jar`。目标服务器联机验证仍待运行。

## 文档

| 文档 | 内容 |
| --- | --- |
| [项目设计](docs/design.md) | 已确认目标、实现现状、设计及待验证事项 |
| [在线存储格式](docs/online-format.md) | 当前在线元数据、数据页与提交格式 |
| [原离线使用指南](docs/usage.md) | 旧离线功能下线说明 |
| [原离线开发者文档](docs/developer-guide.md) | 历史实现记录 |
| [原离线归档格式](docs/archive-format.md) | 历史格式记录，不定义当前在线格式 |
| [基准记录](docs/benchmarks.md) | 原离线实现的历史测量 |

## 许可证

采用 [MIT License](LICENSE)，版权所有者为 awszqsedxzaw；依赖许可见[第三方许可说明](THIRD_PARTY_NOTICES.md)。

原离线实现的投影结构参考 [Litematica](https://github.com/maruohon/litematica)，构建结构参考 [fabric-mod-template](https://github.com/Fallen-Breath/fabric-mod-template)，Minecraft 源码仅作为只读格式参考。
