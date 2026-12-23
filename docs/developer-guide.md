# 开发指南

本文按当前源码描述架构和行为。首次接手时建议依次阅读本页、[格式规范](online-format.md)、[错误表](errors.md)和 `StorageSelfTest`，再从命令入口追踪一次上传。产品与环境约束见[设计约束](design.md)。

## 1. 工程与运行环境

所有业务类在 `awszqsedxzaw.cloudarchive` 包下。模组 ID 为 `cloudarchive`，版本为 `0.1.0`。`fabric.mod.json` 的 `environment` 为 `client`，虽然入口使用 `ModInitializer`，仍只在客户端加载。

| 依赖或工具 | 固定构建版本与作用 |
| --- | --- |
| Minecraft | 1.20.1 |
| Yarn | 1.20.1+build.1，开发映射 |
| Fabric Loader | 0.14.21 |
| Fabric API | 0.83.0+1.20.1，客户端命令与连接事件 |
| Fabric Loom | 1.2.1，反混淆与 remap |
| MaLiLib | malilib-fabric-1.20.1 0.16.0，初始化、配置、快捷键和占位 GUI |
| zstd-jni | 1.5.2-5，`win_amd64` classifier，压缩与解压 |
| Gradle Wrapper | 8.5，仓库 wrapper |
| 开发 JDK | `C:\applications\Java\jdk-21` |
| Java 编译 | `options.release = 17`，source/target 也为 17 |

MaLiLib 和 Fabric API 通过 `modImplementation` 声明，需另行安装。Zstandard 同时通过 `implementation` 和 Loom `include` 引入，嵌套在 `META-INF/jars`。成品只含 Windows x64 DLL。构建其他目标时需要同时替换编译运行与嵌套依赖的 classifier，并在目标平台执行原生加载和压缩自检，不能只改文件名。

Minecraft 参考源码 `C:\everything\workspace\Minecraft\1.20.1-yarn` 严格只读，其 Yarn build.10 名称与工程 build.1 有差异时，以工程生成映射核对。不要在参考目录执行构建或生成。

```powershell
$env:JAVA_HOME = 'C:\applications\Java\jdk-21'
.\gradlew.bat check build
.\gradlew.bat verifyStorageCore
.\gradlew.bat runClient
```

Loom 客户端运行目录为 `run/client`，服务端运行配置目录为 `run/server`。项目自身不提供文件业务服务端模组。开发客户端仍需配置实际目标服务器和权限。

产物为 `build/libs/cloudarchive-0.1.0.jar` 和源码 JAR。JAR 包含项目及依赖许可。`check` 依赖 `verifyStorageCore`，后者是运行测试 main 的 `JavaExec`，并非一套 JUnit 测试框架。

## 2. 源码地图

| 类或目录 | 职责与主流程关系 |
| --- | --- |
| `CloudArchiveMod` | 注册 MaLiLib 初始化处理器，提供日志器 |
| `CloudArchiveInitHandler` | 注册命令、配置、快捷键和菜单回调 |
| `config/CloudArchiveConfig` | 读取和保存 `config/cloudarchive.json` 的 `Hotkeys` |
| `config/Hotkeys` | `openGuiMainMenu` 默认 `N`，`RELEASE_EXCLUSIVE` |
| `input/InputHandler` | 向 MaLiLib 注册按键和分类 |
| `gui/GuiMainMenu` | 仅标题和边框，没有文件列表或操作 |
| `client/ArchiveClientService` | 命令解析、绑定文件、单工作线程、服务构造与异常上报 |
| `client/ArchiveBinding` | 服务器/玩家身份、维度、原点、坐标检查和 type 60 序列化 |
| `client/InventoryObservations` | 维护仅来自入站包的完整库存与单槽快照 |
| `mixin/ClientPlayNetworkHandlerMixin` | 在两个库存处理方法 TAIL 转发观察 |
| `client/MinecraftBookStore` | 阻塞式 `BookStore` 实现、物品生成、容器交互、传送和玩家恢复 |
| `storage/BookStore` | 字节书的读、观察检查后写入、整桶检查边界 |
| `storage/OnlineArchive` | 在线文件 API、私有事务、索引和本地发布日志，实际主流程 |
| `storage/PagedIndex` | 写时复制 B+ 树、页引用、扫描和页缓存 |
| `storage/BinaryFormat` | 带类型与哈希的元数据封装、字符串和 UUID |
| `storage/WritableBookCodec` | 字节负载与原生 `pages` 的 Base64 转换 |
| `storage/ContentBlockCodec` | Zstandard/RAW、原始与存储哈希 |
| `storage/BarrelAddressing` | 编号和 `8×8×8` 相对坐标双向换算 |
| `storage/BarrelAllocation` | 角色枚举、`Slot` 与独立分配辅助 API |
| `storage/ArchiveTree` | 独立内存目录模型，在线主流程只复用其名称校验 |
| `storage/CommitCoordinator` | 独立提交协调抽象及自检，在线主流程不用其 Backend |
| `transfer/TransferJournal` | 独立任务日志编码及自检，在线主流程不用它保存发布进度 |
| `StorageSelfTest` | 无测试框架的存储自检入口和内存后端 |

特别注意后三个辅助组件的存在不代表在线主流程按它们的模型运行。在线根目录的父节点为自身，`ArchiveTree` 则为 `null`；在线描述槽为 1/2，`CommitCoordinator` 的抽象索引为 0/1；在线任务使用 `publication` 等文件，`TransferJournal` 使用 `.task`。

可直接从以下源码入口开始阅读。

- [命令服务](../src/main/java/awszqsedxzaw/cloudarchive/client/ArchiveClientService.java)
- [在线服务及事务](../src/main/java/awszqsedxzaw/cloudarchive/storage/OnlineArchive.java)
- [Minecraft 适配](../src/main/java/awszqsedxzaw/cloudarchive/client/MinecraftBookStore.java)
- [索引实现](../src/main/java/awszqsedxzaw/cloudarchive/storage/PagedIndex.java)
- [公共记录封装](../src/main/java/awszqsedxzaw/cloudarchive/storage/BinaryFormat.java)
- [自检和模拟后端](../src/test/java/awszqsedxzaw/cloudarchive/storage/StorageSelfTest.java)

## 3. 初始化与线程

```text
Fabric -> CloudArchiveMod.onInitialize
       -> MaLiLib InitializationHandler
       -> CloudArchiveInitHandler.registerModHandlers
       -> ArchiveClientService.register + config + keybind

client command -> parse -> BUSY compareAndSet -> capture binding
               -> single daemon cloudarchive-transfer worker
               -> MinecraftBookStore + OnlineArchive
               -> mount unless init -> dispatch operation
               -> BookStore.close -> BUSY false
```

无参 `/cloudarchive` 只显示命令列表。有参命令由 `StringReader.readString()` 循环解析，未引用的 `/`、盘符、空格或中文不能视作任意普通字符。参数数量通常在已经构造存储并挂载之后才检查，因此参数错也可能已发生库存和传送交互。

`BUSY` 只在客户端进程内防止第二条归档命令，不是跨客户端锁。绑定读取和服务器身份核对在客户端线程进行，避免排队后切服重定向。实际命令服务只创建单个 daemon 工作线程，异常记录 WARN 并聊天提示，最后释放 `BUSY`。

`MinecraftBookStore` 构造禁止客户端主线程调用。每次 Minecraft 操作通过 `onClient(Callable)` 投递给主线程，`CompletableFuture.get` 最长等待 25 秒。条件等待默认 20 秒，每轮约隔 25 ms，单轮主线程调度可能使真实总时间更长。中断恢复 interrupt 标志并抛 `IOException`。

`InventoryObservations` 只在主线程使用，不加锁。join/disconnect 清快照并递增 sequence。全量库存包保存每个物品副本、revision 和 cursor，新的非零 syncId 会清理旧非零容器。单槽包递增 sequence，只有已有库存快照才可更新。syncId `-2`、原始快捷栏槽 0 至 8 另映射到玩家窗口槽 36 至 44。它不对所有协议特例做完整状态机建模。

## 4. `BookStore` 合约

| 方法 | 合约 |
| --- | --- |
| `read(Slot)` | 返回实际观察到的负载，空槽为 `null` |
| `inspect(barrelId)` | 返回 27 项，位置与桶槽一致 |
| `compareAndSet(slot, expected, replacement)` | 先核对当前内容与 expected，写 replacement，空引用表示空槽 |
| `close()` | 允许实现恢复玩家现场，默认空实现 |

服务层要求独占访问实例，写后还有字节回读。实现不能将本地预测或“包已发送”当成服务端完成。Minecraft 实现的 CAS 是客户端检查和交换协议组合，不具有服务器条件比较指令的原子性。

当前 `read` 实际调用整桶 `inspect`，每次都可能打开、同步并解码全部 27 槽。桶中任意一个未知物品即可使读取其他槽也失败。没有只同步一本书的优化，容量与流量评估要考虑整桶物品同步。

## 5. Minecraft 客户端适配

### 5.1 绑定

`ArchiveBinding` 是 `(server, player UUID, dimension, x,y,z)`。联机服务器身份为地址的小写字符串前加 `remote/`，不做 DNS 或端口别名归一化。集成世界为存档绝对规范路径前加 `local/`。玩家必须为同一 UUID。

`requireServer` 不要求当前维度等于绑定维度，后续允许传送。`position` 使用 `Math.addExact`，X/Z 绝对值必须小于 29,999,984。世界高度、实际 world border 和区块是否可用在交互时检查。

只有一个当前 `binding` 文件，没有多绑定选择器。任务目录再按完整绑定编码的 SHA-256 分组。存在 `staging-state` 时禁止重绑。

### 5.2 玩家库存同步与暂存

专用快捷栏索引为 8，即用户第九格；玩家窗口槽为 44；三行容器对应玩家暂存槽为 62。服务构造要求创造模式和客户端判定 OP 2 级，后续连接检查持续要求创造模式但不逐次重新判定 OP 级别。

初始化先要求鼠标光标为空并关闭当前容器。向窗口 0 发送将快捷栏槽与自身 SWAP 的 `ClickSlotC2SPacket`，revision 刻意使用旧值，预期服务器返回权威玩家库存。要求新 sequence 的完整快照且至少 45 槽。

保存原物品、当前位置维度与坐标、朝向、选中栏、飞行状态。若存在遗留状态，先恢复并再次同步。将允许的中间物品哈希持久化后清空暂存槽，选中第九格并开启飞行。

设置暂存物品使用 `CreativeInventoryActionC2SPacket(44, desired)`，等待 syncId 0 的新观察确认。该等待是否适合目标服务器实际确认行为尚未验证。

### 5.3 到达与开桶

同维度、区块已加载且眼睛到目标中心平方距离小于 25 时直接尝试交互，否则传送到桶外侧。目标 Z 相对原点小于 4 时使用 `originZ - 1.5`，否则使用 `originZ + 9.5`，X/Y 为目标坐标加 0.5。

传送命令为 `execute in <dimension> run tp @s <x> <y> <z>`，返回时追加 yaw/pitch。先等玩家到目标距离平方小于 2，再等维度、区块和眼睛距离平方小于 49。这个客户端门槛不等同于服务器允许的实际交互距离。

开桶检查方块为 barrel、无潜行、光标为空、暂存物品是空或书与笔、选中格未改变。调用 `interactBlock`，使用桶中心、`Direction.UP`、主手。等待三行 `GenericContainerScreenHandler`、63 槽、更新 sequence 且 cursor 空。没有方块视线保证、额外通路搜索或观察者模式回退。

### 5.4 单槽写入

1. 打开目标桶，解码旧槽，与 expected 字节比较。
2. 相同 replacement 直接返回，否则构造一本书或空栈。
3. 持久化 original、当前 staging、旧槽与 desired 的允许哈希。
4. 创造库存设置暂存物品并等待服务端观察。
5. 重新打开目标桶，要求目标物品和容器暂存物品仍等于预期。
6. 发送带当前 syncId/revision 的 `SWAP` 点击，button 为快捷栏索引 8，不做本地点击预测。
7. 等待同一容器的新观察同时满足目标为 desired、暂存槽为 old。
8. 更新允许状态，再次打开桶进行新鲜回读。

写入后暂存槽承接旧物品，后续可由创造库存替换。该机制依赖创造权限，不是生存库存搬运算法。读取的存储物品要求数量为 1、类型为 `WRITABLE_BOOK`、NBT key 集合严格等于 `{pages}`。

### 5.5 关闭与恢复

`close` 先同步玩家库存，若有状态文件则恢复原物品，再传送回保存位置和朝向，最后恢复选中格及飞行。允许的候选物品之外的内容会导致停止，避免静默覆盖未知物品。

恢复物品后立即删除 `staging-state` 和 `staging-original`，随后返回位置的失败无法通过这两份记录再次完整恢复。初始化、关闭中的异常也会进入命令失败提示，不能将“命令报错”直接等同于事务未提交。

## 6. 元数据与文件模型

在线根 UUID 固定全零，父 UUID 也为全零。节点记录含 UUID、父 UUID、名称、目录标志、长度和完整 SHA-256。目录长度为 0、哈希为空，文件哈希为 64 位小写十六进制。

节点与块保存在同一 `PagedIndex`，精确键和字段见格式规范。目录查找键使用父 UUID 和名称的 `Locale.ROOT` 小写形式，显示名保留原大小写。没有路径字符串到全树缓存，每个路径组件单独查索引。

路径解析不接受绝对路径、冒号、空组件和相对父目录。规范化仅替换反斜杠并逐组件校验，不使用操作系统路径来解释在线路径。`ArchiveTree` 独立 API 的 `/` 根及路径规范化语义不同，不应借其 API 推断命令行为。

`list` 对文件返回单元素列表，对目录扫描直接孩子。`mkdir` 不创建缺失父级。`move` 接收完整目标路径，可同时移动和改名，向上检查祖先避免环。`delete` 递归移除节点和文件引用，不立即擦除数据书。

### 6.1 在线服务 API 速查

方法均为同步调用，除构造器外的正常读取或修改操作需要先成功 `mount` 或 `initialize`。`archiveId()` 和 `version()` 不做未挂载状态保护，提前调用可能触发空引用。对 Minecraft 后端必须在工作线程执行。

| 签名 | 返回、状态与注意事项 |
| --- | --- |
| `OnlineArchive(BookStore, Path tasks)` | 规范化任务目录、检查链接并创建目录，不自动挂载 |
| `initialize(int barrelCount)` | 创建新存储区并挂载，只适用于空桶 |
| `mount()` | 读取有效入口并刷新本实例 header、commit、root、catalog |
| `archiveId()` / `version()` | 返回最近挂载的身份和版本，不主动访问服务器 |
| `list(String)` | 不可修改的 `List<Node>`，文件也可列出 |
| `exists(String)` | 解析结果是否非空，非法路径和损坏元数据仍抛异常 |
| `mkdir(String)` | 发布目录创建并重挂载 |
| `rename(String path,String name)` | 发布名称修改并重挂载 |
| `move(String source,String destination)` | destination 是含新名称的完整路径 |
| `delete(String)` | 递归删除逻辑引用，发布并重挂载 |
| `includeBarrels(int total)` | 校验新增空桶、更新总数并发布 |
| `planUpload(Path,String,boolean)` | 返回 `UploadPlan`，包含规范化源、目标、模式、版本、指纹、令牌和三种计数 |
| `upload(UploadPlan,String confirmation)` | 返回发布事务 UUID；普通上传 confirmation 可为 null，镜像要求精确匹配 |
| `download(String,Path)` | 下载文件或目录到不存在的完整本地目标 |
| `verify(String)` | 校验文件或目录实际内容，无返回统计 |
| `pendingTasks()` | 枚举当前 tasks 路径下带 publication 的目录 UUID，不读每份记录确认归档身份 |
| `resume(UUID)` | 继续或收尾发布，内部会核对归档和提交，特定初始化恢复可在未挂载实例使用 |
| `cancel(UUID)` | 先重挂载，再判定已提交或可清理，已提交不撤销 |
| `reclaim()` | 返回处理的所有权记录数量，包含服务器已空的可回收记录 |
| `atomicWrite(Path,byte[])` | 公开静态本地持久化辅助函数 |

`Node` 和 `UploadPlan` 是 public record，调用方拿到的是元数据值。`Node` 本身没有构造器不变量检查，存储读取器另作验证。没有公开“修改 Node 后直接保存”的 API。

### 6.2 读写成本

挂载通过根描述和一条索引路径确认根节点，不自动扫描全库。按路径读取目录会查每个路径组件，再扫描孩子前缀。重命名、移动和删除不会下载并重传文件内容，但普通事务准备与发布仍会收集全树页、活跃块和角色。

当前没有独立持久化的块引用计数，靠扫描 U/ 和 B/ 判断存活。镜像先做远端树遍历，上传还可能读取已存在块进行去重验证。下载一小段数据仍需获取所在块和有关桶的完整物品同步。文档中“按需分页”不等于所有写操作或网络传输都只访问一条树路径。

## 7. B+ 树

每个元数据页占独立书。节点最多四个键，内部节点正常最多五个孩子。读入校验允许最多五个键，写入五键时会拆分。插入使用 Java `String.compareTo` 顺序，内部等于分隔键时进入右孩子。

叶保存键及最长 1,200 字节内联值。新键最长 2,048 UTF-8 字节。值为 `null` 表示墓碑，`put(key,null)` 对不存在键直接返回。删除不会合并页、移除分隔键或降低树高。

修改复制根到叶路径。叶拆分时中间键保留在右叶并提升副本，内部拆分时中间键只提升到父。`retired` 收集替换页，`Pages.discard` 仅删除本事务此前暂存的元数据页，已提交页保留以保护旧根。

读页先核对引用中的字节长度和 SHA-256，再解码 type 10。LRU 最多 64 个解码页。点查、更新、扫描及引用遍历深度均限 96。前缀扫描按分隔键范围剪枝，没有叶链。`references` 递归遍历所有页。

缓存有界不能代表整体内存有界。事务加载全部桶角色、构造活跃槽集合，清理块会收集块键，目录扫描也构建列表，上传清单最多十万条。服务实例仅供一个工作线程使用，不提供并发安全保证。

## 8. 上传规划与暂存

### 8.1 源快照

`snapshot` 将输入绝对化和规范化，检查祖先符号链接，使用 `NOFOLLOW_LINKS` 读取属性。目录用 `Files.walk` 枚举，源根排除在条目表外，`TreeMap` 按相对路径排序，记录文件和目录。

单条源记录为 path、relative、directory、size、修改毫秒时间和 `fileKey` 字符串。总清单指纹包含源根路径、根类型、根修改时间与 fileKey，并按排序加入所有条目的类型、大小、修改时间、身份。它是属性指纹，不是所有源内容的预先哈希。

最大十万后代、深度 128，清单相对路径小写去重。目录本身大小记零。符号链接和特殊文件拒绝，普通权限、读取失败由 Java I/O 传播。

### 8.2 计划与镜像

`planUpload` 先要求远端目标是目录，然后扫描源。普通文件在目标内使用本地 basename，目录使用其内容相对路径。已有节点类型必须一致。

计划统计新增、替换和镜像删除，替换不等于内容真正改变。确认字符串是对归档 UUID、版本、目标 UUID、mirror 布尔和属性指纹拼接 UTF-8 后的 SHA-256。`upload` 会重算计划要求整个 record 相等，镜像另要求令牌一致。

目标节点查找不区分大小写，而 mirror 的 incoming/names 集合及路径比较区分大小写，当前有语义不一致。不要将该实现描述为已经可靠支持仅大小写不同的镜像。

### 8.3 文件块

从文件起点顺序读最多 1 MiB 原始块，同步更新整文件哈希。块键为原始 SHA-256 和原始长度。先查询事务索引，相同块若位于已提交数据，会读回并逐字节与源比较；本事务已暂存数据可直接复用。

未命中时 Zstandard level 3 压缩，仅严格变小时使用，否则 RAW。原始、存储字节均带哈希。压缩负载顺序写入 64 KiB 的数据书缓冲，可跨书，同一事务不同文件可共书。空文件没有块。完成文件后校验源属性和实际长度，并保存节点。

从旧文件删除 `U/` 引用，再创建新引用。`pruneBlocks` 遍历全部 `U/` 和 `B/`，将无引用块及其范围记录写为空值。因此每次更新虽然索引写时复制，事务仍有全局扫描成本。

### 8.4 槽位分配与本地预算

事务读取全部桶角色，先搜索相同角色，再搜索 `FREE` 桶。只使用服务端观察为空且未 reserved 的槽，按桶编号和槽顺序搜索。已提交活跃页和数据书全部保留，不原地覆盖。一个桶一经赋角色，后续不自动改角色。

本地暂存书为 `book-<barrel>-<slot>` 原始负载，元数据和数据共用命名。`stage` 每次增加累计 diskBytes，默认预算 4 GiB，可用 JVM 属性调整。被本事务替换的元数据页 discard 时扣减；这不是文件系统可用空间查询，也不统计所有记录和孤立目录。耗尽空间还可能由系统异常报出。

大部分新书在 `publish` 前只保存在本地，读取现有数据、容器交互与玩家状态已经发生。没有逐原始块进度 journal，所以准备阶段中断无法继续尚未准备的源文件部分。

## 9. 发布、挂载和恢复

### 9.1 初始化与普通更新

初始化先检查全部显式桶的 27 槽为空，随机生成归档 UUID，预置桶 1 为元数据、桶 2 为数据，其余 `FREE`。创建零 UUID 根节点，通过同一事务发布路径写入。初始版本为 1，第一次有效描述写槽 2。

普通 `begin` 先比较原提交字节，再拒绝任何含发布记录的未决任务。构造事务时遍历分配索引并收集所有活跃书。空间或字段错误可能在生成发布记录前出现。

### 9.2 发布顺序

1. 刷新数据书，清理无引用块记录。
2. 保存桶总数，重复写角色表直至因元数据扩展引起的角色变化稳定。
3. 从候选索引收集存活书，移除不再需要的本地暂存书。
4. 选择非活动描述槽，生成版本加一的 descriptor 和 commit。
5. 保存 type 42 `publication`，含旧 commit 与旧非活动 descriptor 原字节。
6. 初始化时写入口 header。
7. 按暂存文件名字符串顺序上传各书，以空槽为 expected，并逐本回读。
8. 再核对源指纹与旧 commit。
9. 更新并回读 descriptor，再更新并回读 commit。
10. 将暂存书哈希写入所有权目录，清理本地任务文件。
11. API 重挂载新根。

暂存文件的字典序不等于数字桶序。数据和元数据都在最终提交前写入，顺序由文件名决定。服务层按字节验证，挂载不因其他描述代数更高而切换。

### 9.3 挂载

读取入口槽 0 的 header、槽 3 的 commit，再读指定的槽 1 或 2。校验 archive UUID、版本和完整描述记录哈希，构造只读索引并验证根节点。不是启动时遍历全库，也不是自动完整内容校验。

`BookStore` 的整桶读取会验证入口桶每个非空物品的原生结构，因此入口未用槽中的陌生物品也可能阻断挂载。

### 9.4 恢复与取消

`resume` 对比远端 commit。若等于预期新提交则挂载并清理；若不等于起始提交就停止。起始提交仍在时，核对源，逐槽容许“空”或“与暂存期望相同”，其余停止，再校验旧 commit、更新描述和提交。

`cancel` 先挂载。若事务已经提交只清本地记录，不能撤销。未提交时遍历暂存书，仅对活动根无引用且服务器字节匹配的槽执行清空，然后记录所有权并清理任务。既非起始也非目标提交则拒绝。

在线类的 `resume` 可在未 mount 状态恢复部分初始化，这是自检路径。命令层在 dispatch 前对所有非 init 命令 mount，导致初始化未成形时无法走到该 API。不可用底层测试结果承诺命令可恢复所有初始化断线。

### 9.5 回收

只依据活动索引所有页与 `U/` 引用块的范围求 live 集合，不将非活动描述当成第二个用户版本。存在未决 publication 时禁止回收。对所有权目录的每个记录，若无活动引用且服务器当前哈希匹配，则清空槽并删记录。未知改变立即停止，已经回收的前序槽不回滚。

没有扫描所有未引用书并推断所有权的机制，没有部分书碎片整理，也没有依靠 UUID 自行接管其他客户端遗留的恢复任务。

## 10. 下载与校验

单文件的身份为 `archiveUUID/fileUUID/size/sha256`。目标必须不存在。临时文件旁有 `.resume` 文本，匹配才继续。扫描 `U/<fileUUID>/` 的按零补齐偏移排序引用，读取块全部范围，验证存储哈希、解压后长度与原始哈希，再写到输出。

若临时文件已有完整块，仍重新读取远端并比较本地对应字节。若只有半块，截断到块前重写。每块 `force(false)`，最终核对累计长度、整文件哈希、截断精确长度并 `force(true)`，普通 move 到最终目标，最后删进度文件。网络重传量未优化。

代码按扫描顺序累计偏移，未逐条解析 `U/` 键里的数字检验连续性，最终文件哈希提供整体结果检查。文件哈希是完整性检查，不是对恶意服务器的身份认证。

目录使用临时兄弟目录，逐子项下载后整体 move。完成子文件会删除自身进度并占据临时路径，目录重试将因子文件已存在而失败。临时目录也没有单独全树进度清单。

`verify` 使用相同内容读和哈希检查，丢弃解码结果，对目录递归调用，不写最终本地文件。读失败、目录遍历过深和本地 I/O 错误照常传播。

## 11. 本地磁盘布局

相对于 Fabric 游戏目录，快捷键与归档运行状态分别存放。

```text
config/
  cloudarchive.json
  cloudarchive/
    binding
    player-state/
      staging-original
      staging-state
    tasks/
      <SHA256(binding编码)>/
        <taskUUID>/
          source
          publication
          book-<barrelId>-<slot>
        owned-<archiveUUID>/
          book-<barrelId>-<slot>
```

| 文件 | 编码与生命周期 |
| --- | --- |
| `cloudarchive.json` | MaLiLib JSON，`Hotkeys` 分类中的 openGuiMainMenu |
| `binding` | type 60，重绑时替换 |
| `staging-original` | `ItemStack.writeNbt` 的原生未压缩 NBT，含完整物品备份 |
| `staging-state` | type 61，绑定、原物品哈希、玩家状态、允许候选哈希 |
| `source` | type 50，上传才有，源绝对路径和属性指纹 |
| `publication` | type 42，生成后该目录才列入 pendingTasks |
| 任务内 `book-*` | 服务器目标书的解码负载，内容保留到完成或取消 |
| `owned-*/book-*` | ASCII SHA-256，无元数据封装，表示该本机已确认管理的书 |
| `*.tmp` | atomicWrite 的替换临时文件，失败可能遗留 |

下载临时输出位于用户指定目标旁，独立于 `tasks`。

`atomicWrite` 检查路径及祖先符号链接，先写同目录 `.tmp`、`force(true)`，优先 `ATOMIC_MOVE|REPLACE_EXISTING`，不支持时退化为普通替换。没有 fsync 父目录，也没有对所有竞态和所有重解析点提供防护承诺。

有残留目录不一定是可恢复任务。`pendingTasks` 仅看目录是否含 publication，再把目录名解析为 UUID；手工添加错误目录名可触发运行时异常。`finishTask` 遇到非普通文件会报错，所有权写入或任务清理失败也可能发生在远端已经提交之后。

## 12. 独立辅助 API

### 12.1 `ArchiveTree`

保存不可变 `Map<UUID,Entry>`，每次变更复制并验证树，版本加一。根的 parentId 为 null。支持文件引用总长度检查、合并/镜像、重命名移动及递归删除。验证唯一根、父目录、节点 ID、大小写同胞名与环。

它的 resolve 接受 `/` 为根并跳过部分空组件和 `.`，parentAndName 使用本地 `Path.normalize`。在线主流程没有继承这些路径语义。数据块引用使用 UUID/offset/length，仅为该模型，无需据此解码在线 `B/` 键。

### 12.2 `BarrelAllocation`

角色数组克隆式更新，桶 0 为 origin，不能缩容。有引用时禁止改角色。独立 `allocate` 接收一份 27 位占用数组，用于按角色查找，不能代表多个桶的完整服务器占用快照。在线事务使用自己的每槽 empty/reserved 结构。

### 12.3 `CommitCoordinator`

独立 Backend 抽象，描述编号 0/1，publish 检查版本、写索引和描述再提交并回读。未像 `OnlineArchive` 保存本地 publication 或使用同一在线二进制结构，不应与在线入口槽混用。

### 12.4 `TransferJournal`

独立 `.task` 日志使用 `CATJ` magic、版本 1、长度与 SHA-256。Task 保存 ID、归档 ID、起始版本、维度原点、源目标、源属性、进度和 State。状态枚举依次为 `PREPARING`、`TRANSFERRING`、`VERIFYING`、`READY_TO_COMMIT`、`COMMIT_UNKNOWN`、`COMPLETE`、`CANCEL_PENDING`。

这些状态没有在在线命令路径中驱动状态机。不要在 UI 中直接读取它来显示当前 `OnlineArchive` 任务进度。完整编码见格式规范。

## 13. 测试覆盖与扩展注意事项

`StorageSelfTest.main` 当前依次执行七个方法。

| 方法 | 实际检查 |
| --- | --- |
| `verifyAddressing` | 0、511、512 边界，0 至 4095 双向换算 |
| `verifyBookAndBlocks` | 1 MiB 随机块往返，损坏存储字节被拒绝；虽然方法名含 Book，没有直接验证 ItemStack 书页 |
| `verifyTreeOperations` | 内存模型目录合并/镜像、移动、改名、删除 |
| `verifyCommitRecovery` | 独立协调器 publish/mount 与旧版本拒绝，没有逐步掉线注入 |
| `verifyJournal` | 独立 Task 序列化往返与截断拒绝 |
| `verifyPagedIndex` | 插入 2,000 项、抽样点查、重建读取器、前缀和全扫描 |
| `verifyOnlineArchive` | 16 桶模拟后端、初始化断线后直接 API 恢复、文件上传下载字节比较、上传断线恢复、目录上传/镜像、重新挂载、删除和回收调用 |

内存后端 `failAfter` 在写入计数归零时抛 IOException，随即恢复后续写能力。不模拟网络延迟、乱序、world save、物品过滤、容器关闭或恶意服务器。回收测试只是调用，没有断言所有引用场景和清空数量。

上述自检不覆盖以下全部情形。修改相关行为时应增加聚焦测试，不能只修改文档声明。

- 参数、名称、类型冲突、根目录和临界深度应测试命令实际语义。
- 对每一个发布步骤注入失败，覆盖成功提交但客户端确认或本地清理失败。
- 镜像大小写、一致性与源变化测试应验证没有范围外删除。
- 下载要覆盖半块、完整块、目录子项已完成和最终 move 后失败。
- 玩家库存确认、跨维度传送和密堆开桶要在目标服务端实测。
- 格式参数变化要同步改读写、限制、损坏数据测试和格式规范，不加入旧格式分支。

后续接入文件管理 UI 时，应通过服务层组织后台操作，并为成功、暂停、不确定提交和清理失败分别呈现状态。当前没有线程安全的通用进度订阅接口，也没有等待后台命令结束的 UI API。新增接口应保留单写者约束及主线程/工作线程边界。

## 14. 目标服务器集成检查

本清单是尚待执行的验收工作，不表示已经通过。

1. 记录客户端全部模组版本、JVM、目标服务器确切构建与规则值，以及代理和压缩配置。
2. 备份测试世界和玩家库存，用空暂存格测试 bind、初始化及只读挂载，确认失败不会覆盖未知物品。
3. 测试原生书页、64 KiB 随机负载及整桶同步，观察创造库存提交、单槽更新和容器交换是否满足当前 await 条件。
4. 分别测试外侧桶、密堆内部桶、跨组、跨区块、传送与返回，记录保护和实际交互距离失败。
5. 对小文件、空文件、不可压缩内容、多块文件、目录合并和显式镜像核对最终字节及范围外条目。
6. 在物品提交前后、交换前后、描述写入前后、提交写入前后及本地清理期间注入断线，核对任务和玩家状态。
7. 测试源改变、陌生物品、外部桶修改、磁盘不足、满元数据空间、错误镜像令牌和损坏记录的拒绝行为。
8. 服务端正常重启和崩溃恢复分别验证数据，保留世界副本，不用客户端确认推断落盘结果。

文档维护时应检查 README 和每份文档的相对链接、`throw new` 固定消息与错误表的覆盖、默认常量、二进制字段顺序和示例参数引用。执行自检只能验证相应测试覆盖到的行为。
