# 错误与限制对照

本页根据当前 `src/main/java` 中的显式异常和命令状态消息整理。英文保留以便搜索聊天和日志，中文说明触发条件与处理方向。动态值用尖括号表示，多个相同消息只列一次。

这不是任意运行环境全部异常的封闭清单。文件系统、Brigadier、JVM、Fabric、MaLiLib、Minecraft 和其他模组还可能直接抛出异常，见最后一节。某些危险操作不会报错，例如合法的递归删除和已确认的空目录镜像，必须阅读[用户指南](usage.md)中的操作语义。

## 1. 先看外层消息

| 消息 | 意义与行动 |
| --- | --- |
| `Archive task started` | 仅表示入队，不是成功或已提交 |
| `An archive task is already running` | 单任务门禁尚未释放，等待当前命令和玩家恢复退出 |
| `Archive command failed.` | 绑定、状态目录或入队前失败，后接详细原因 |
| `Archive task stopped.` | 工作线程操作或关闭清理失败，结果可能尚未提交，也可能已经提交 |
| `Pending tasks and player recovery data are retained.` | 外层统一提示，不保证该失败已生成可续传 publication |
| `Published task <UUID>` | 上传主操作已发布，仍可能发生退出和玩家恢复失败 |
| `Pending task <UUID>` | 当前绑定下存在带 publication 的本地目录 |
| `Mirror plan adds ..., replaces ..., deletes ... entries` | 汇总计划，没有逐路径列表 |
| `Mirror confirmation <token>` | 令牌仅匹配当前计划，源或提交改变后须重算 |
| `Reclaimed <n> unreferenced books` | 本次依据本机所有权记录处理的数量，不代表全库已整理 |

不要把 `cancel` 当成撤销已提交修改，不要因为未输出完成提示就重复初始化。出错时先保存日志、任务目录和世界备份，再判定提交状态。

## 2. 参数、身份和绑定

| 消息 | 触发条件与处理 |
| --- | --- |
| `Quote paths containing spaces or drive letters, and use forward slashes` | StringReader 在非法无引号字符处无法前进，给路径或中文参数加双引号，本地使用 `/` |
| `Wrong argument count for <command>` | 参数多或少，按完整命令表重试，不能将路径空格当作一个参数 |
| `Usage /cloudarchive ls [remote-path]` | `ls` 超过一个路径参数 |
| `Unknown archive command` | 子命令不存在或大小写不匹配 |
| `Join a world before binding an archive` | 客户端没有玩家或世界，先进入世界 |
| `Could not identify the connected server` | 既没有本地存档身份也没有远程服务器条目，保留日志检查环境 |
| `The bound server or player is not connected` | 未连接、服务器地址身份不同或玩家 UUID 不同，连接原服务器/角色 |
| `Restore the pending staging slot with the current binding before rebinding` | 遗留 staging-state，先处理原绑定的玩家恢复，不要直接删文件 |
| `Archive position exceeds the Minecraft world boundary` | 计算后 X/Z 绝对值达到 29,999,984，使用范围内的存储区 |
| `Archive position overflow` | 编号、原点加法或坐标换算溢出，检查绑定或损坏引用 |

坐标和桶数量用 Java int 解析，`resume/cancel` 的 ID 用 `UUID.fromString`。非整数、越 int 范围或非法 UUID 可能显示 Java 自带消息，不会都变成上述固定英文。绑定文件缺失也通常显示系统文件错误。

## 3. 玩家、容器与网络观察

| 消息 | 触发条件与处理 |
| --- | --- |
| `Archive I/O must run on the archive worker thread` | 开发者从主线程构造了 MinecraftBookStore，修正线程调用 |
| `Archive transfers require creative mode and OP level 2` | 构造时创造或 OP 判断失败，即使是只读命令也受约束 |
| `Archive connection or creative mode was lost` | 中途失去连接、交互管理器或创造模式，恢复相同环境后再分析任务 |
| `Empty the inventory cursor before starting archive I/O` | 初始光标拿着物品，放回原槽再启动 |
| `Unexpected cursor item, stopping archive I/O` | 开桶前鼠标持物，停止手动库存操作并核对现场 |
| `Server cursor is unexpectedly occupied` | 服务端容器快照的 cursor 非空，需查同步或外部交互 |
| `Stop sneaking before archive container access` | 玩家潜行，退出潜行 |
| `Staging slot is not safe for container interaction` | 记录的暂存物品既非空也非书与笔，核对恢复状态，禁止绕过 |
| `Player changed the dedicated staging slot` | 第九格与追踪的 staging 不同，不要在任务中移动该格 |
| `Dedicated staging slot changed unexpectedly` | 创造库存提交前发现暂存格被改动，保留未知物品和状态 |
| `Selected hotbar slot changed during the transfer` | 第九格不再选中，避免切栏或其他模组自动切换 |
| `An explicitly addressed barrel is missing` | 指定坐标方块不是桶，核对布局、绑定及世界修改 |
| `Bound archive dimension, chunk or block position is unavailable` | 维度、区块、世界高度或边界检查失败 |
| `Archive exceeds the current world height or border` | 等待到达时发现桶超出实际世界范围 |
| `Invalid teleport destination` | 维度 ID 无法解析或坐标非有限数，检查恢复记录或开发调用 |
| `The expected barrel container is no longer open` | 当前不是三行容器，可能被关闭或替换 |
| `Container closed while awaiting server confirmation` | 等待写入确认期间 syncId 改变，不要关闭窗口 |
| `Target server slot changed before writing` | 首次观察与 expected 字节不同，停止外部库存写入并核对版本 |
| `Target or staging slot changed before the server swap` | 创造物品提交后重新开桶，目标或第九格不符 |
| `Server inventory changed immediately before writing` | 发送交换前再次核对失败，检查外部写入和同步 |
| `Target slot failed fresh container read-back` | 交换确认后再次打开仍不符，结果不确定，保留任务核查 |
| `Archive book exceeds the selected capacity` | replacement 超过 65,536 字节，属于格式/开发调用问题 |
| `Archive worker was interrupted` | 工作线程等待主线程时被中断，保留记录 |
| `Minecraft client thread did not respond` | 主线程任务 25 秒未完成，检查卡顿、日志和模组冲突 |
| `Minecraft archive interaction failed` | 主线程发生其他异常，必须看 cause |
| `Archive transfer paused while awaiting <label>` | 观察轮询休眠被中断，保留记录 |
| `Timed out waiting for <label>, task remains recoverable` | 20 秒观察等待未满足，是否真正可恢复仍取决于 publication 和提交状态 |

`label` 当前可能为下列值，超时并不指向唯一根因。

| label | 正在等待的事实 |
| --- | --- |
| `player inventory synchronization` | 窗口 0 的新权威完整快照 |
| `creative staging slot server confirmation` | 创造提交后的第九格服务端观察 |
| `barrel container synchronization` | 三行、63 槽、sequence 更新的桶窗口 |
| `container slot confirmation` | 桶槽和暂存槽同时变成预期交换结果 |
| `archive dimension, chunk and reach synchronization` | 维度、区块和客户端距离门槛 |
| `OP teleport` | 传送后实际玩家位置和维度 |

这些等待可能受服务端保护、交互距离、密堆遮挡、规则不匹配、整桶包被拒绝、代理、模组或客户端冻结影响。当前没有自动探测并修复所有根因的机制。

## 4. 玩家备份恢复

| 消息 | 触发条件与处理 |
| --- | --- |
| `Staging recovery belongs to another server binding` | 保存的绑定与当前绑定不同，保留原文件和物品，查找原绑定 |
| `Invalid staging recovery candidates` | 允许哈希候选数不在 1 至 8，记录损坏或不兼容 |
| `Original player staging item backup failed integrity verification` | staging-original 与保存哈希不符，不能盲目恢复 |
| `Staging slot contains an unknown item, preserving it and the recovery record` | 当前第九格不匹配任何允许候选，未知物品保持原样，需要人工分析 |

恢复依赖完整 `staging-state`、`staging-original` 和原绑定。删除其中一项可能同时失去恢复证据。没有专门强制恢复命令，正常下一次 I/O 会尝试处理，无法进入 I/O 时需开发排查。

## 5. 初始化、扩容和分配

| 消息 | 触发条件与处理 |
| --- | --- |
| `Initialization needs 3 to 100000 explicitly selected barrels` | 初始总数越界，至少 3，最多 100,000 |
| `Initialization requires completely empty existing barrels` | 初始化检查发现非 27 槽或有非空项，已有归档不能再次 init |
| `New barrel count must grow the explicitly selected archive region` | include 总数没有增大或超过上限，参数是新总数 |
| `Additional barrels must already exist and be completely empty` | 新增区域桶不空或结构不符，先手工准备 |
| `Origin commit slot changed during initialization` | 初始化发布发现入口 slot 3 非空，停止并保留现场 |
| `Insufficient empty <METADATA或DATA> book slots, add and include existing barrels` | 对应角色和可转用 FREE 桶没有可用空槽，预留空间或回收；include 自身也需元数据空间 |
| `Metadata page exceeds the selected book capacity` | 生成元数据页超过 header 容量，检查实现/异常数据 |
| `Transfer staging disk budget exceeded` | 事务暂存计账超过 JVM 属性预算，默认 4 GiB，保留现场，调整前评估资源 |
| `Barrel allocation count is invalid` | 已提交总桶数不在 3 至 100,000，元数据异常 |
| `Barrel role entry is invalid` | 角色表桶号越界或非零桶写为 ORIGIN |
| `Barrel allocation table is incomplete` | 没有完整覆盖所有非零桶角色，不能猜测未记录桶用途 |

角色字节非法、空角色值或 A/ 键非整数还可能触发 Java 越界或数值解析异常，不都显示上述受控消息。此类元数据不应手工改值后继续回收。

## 6. 云端路径和文件操作

| 消息 | 触发条件与处理 |
| --- | --- |
| `Archive paths must be relative` | null、绝对前缀或包含冒号，根目录应为 `""` |
| `Invalid archive entry name` | 空名、点/双点、禁用字符、尾点/尾空格或超过 1,024 UTF-8 字节 |
| `Archive path exceeds its depth limit` | 超过 128 组件 |
| `Archive path does not exist` | 某组件找不到，先核对 ls 与完整路径 |
| `An archive path component is a file` | 试图在普通文件下面继续解析子路径 |
| `Parent path is not a directory` | 目标父路径实际为文件 |
| `This operation cannot target the archive root` | 需要父路径和末名称的操作收到了空根路径 |
| `Directory destination already exists` | mkdir 目标已被任何节点占用 |
| `Move destination already exists` | move/rename 目标是另一个节点，没有覆盖移动 |
| `The archive root cannot be moved or renamed` | 在线根不可移动和改名 |
| `The archive root cannot be deleted` | 在线根不可删除 |
| `Directory move creates a cycle or exceeds the depth limit` | 移进自身子树，或向上检查达到 256 层 |
| `Archive directory depth exceeds its bound` | 遍历深度达到 128，下载/校验/镜像等递归操作停止 |
| `Directory removal exceeds the depth limit` | 递归删除深度大于 128 |

同胞名称以小写形式唯一。没有“自动创建所有父目录”、覆盖移动和删除确认弹窗。合法空目录镜像、递归 delete 会直接删除可见目录引用。

## 7. 源扫描、上传和镜像

| 消息 | 触发条件与处理 |
| --- | --- |
| `Upload destination must be a directory` | 云端目标存在但为文件，传目标目录而非目标文件路径 |
| `Mirror synchronization requires a directory source` | 对普通文件请求镜像，应使用 upload 或目录源 |
| `File and directory type conflict at <path>` | 本地与云端同一路径类型不同，不做隐式递归替换 |
| `Upload plan or source changed, or mirror confirmation is missing` | 重算计划不相等或令牌不符，源稳定后重新 plan |
| `Source parent directory was not enumerated` | 构造上传树时找不到父 ID，清单不一致或实现问题 |
| `Source listing or attributes changed while staging` | 暂存完成后清单指纹变化，停止修改源，重新发起 |
| `Source identity or attributes changed` | 单文件读前或读后属性检查失败 |
| `Source file grew while staging` | 实际读到字节超过原始大小 |
| `Source length changed while staging` | 文件结束后总字节不等于原大小 |
| `Source identity, listing or attributes changed, regenerate the upload plan` | 发布或续传时与 source 中指纹不一致，旧任务不能强行续传变更后的源 |
| `Source task exceeds the enumeration bound` | 目录后代超过十万或相对深度大于 128 |
| `Source contains case-conflicting paths` | 本地清单有小写相同的不同相对路径 |
| `Links and special files are unsupported` | 源是符号链接、特殊文件或既非目录也非普通文件 |
| `Symbolic link in local archive path` | 源、目标或受保护状态路径的某个现有祖先是符号链接 |
| `Deduplication candidate differs from source content` | 已存在相同块标识的数据与源逐字节不同，停止写入并核查损坏 |

文件读取失败、中断、磁盘不足和目录扫描异常也会停止。源属性校验不是原子快照，不能用它合理化边上传边改文件。镜像大小写风险见用户指南，不一定以类型冲突形式报出。

## 8. 下载和校验

| 消息 | 触发条件与处理 |
| --- | --- |
| `Directory download requires a new output path` | 最终目录目标已存在，选择不存在路径 |
| `Archive entry escapes its download directory` | 解码名称构成目录逃逸，停止，视为异常元数据 |
| `Download output already exists` | 最终文件存在，或目录下载重试遇到已完成子文件；不支持直接覆盖 |
| `Download resume identity differs` | `.resume` 与当前归档/文件/长度/哈希不符，保留后改用新目标或分析 |
| `Unrecognized download temporary file` | 有 part 而无可识别进度，不能直接信任或覆盖 |
| `Previously downloaded bytes failed verification` | 本地已完成块字节与远端校验块不相同，停止并保留现场 |
| `Downloaded file length or SHA-256 differs` | 最终累计长度或内容哈希不符，不发布最终文件 |
| `File verification failed at <name>` | verify 的整文件校验失败，块校验也可能先报其他错误 |

目录中断后不能保证整树重跑，选择新目标或按文件恢复。最终 move、删除进度或目录创建可能由系统抛出失败，最终目标可能已存在且正确，需要独立核验。

## 9. 提交、任务和回收

| 消息 | 触发条件与处理 |
| --- | --- |
| `Commit record does not select a valid archive root` | UUID、版本或描述哈希无法匹配提交，不自动切换另一个根 |
| `Archive root directory is invalid` | 根节点不是预期目录 |
| `Task belongs to another storage archive` | resume 的 publication 与当前 archive UUID 不同 |
| `Task belongs to another archive` | cancel 检查到归档 UUID 不同 |
| `Task base commit changed, stopping resume and reclamation` | 当前提交既非预期完成状态，也非任务起点，保留任务 |
| `Pending target slot contains unexpected contents` | resume 的槽既非空也不等于暂存书，不能覆盖 |
| `Archive changed while resuming` | 续传准备后再次读 commit 已变，停止 |
| `Cannot determine task commit state` | cancel 时无法证明未提交或正好已提交，不清远端 |
| `Resume or cancel pending tasks before reclaiming` | 回收前发现未决 publication |
| `A pending upload must be resumed or cancelled first` | 新写事务前发现未决 publication，包含非上传元数据事务 |
| `Unreferenced slot was modified externally, stopping reclamation` | 本机所有权哈希与远端不同，即使无引用也不删除 |
| `Unexpected file in transfer task directory` | finishTask 遇到非普通文件，保留并分析目录污染 |
| `Invalid staged book filename` | `book-*` 名称不为三段结构 |
| `Invalid staged book address` | 暂存文件桶号或槽号无法构造合法 Slot |
| `Observed server state differs from the expected bytes` | 多个检查点的统一字节不匹配，查看堆栈定位阶段 |
| `Required archive book or metadata entry is missing` | 入口、页或索引必需项为空，可能尚未初始化、初始化中断或已损坏 |
| `Read-only metadata view` | 开发代码试图通过挂载只读 Pages 写入 |

`tasks` 不扫描并接管其他客户端状态，也不列 publication 之前的残留目录。命令层预挂载使损坏入口或初始化未完成时可能无法执行恢复命令，不存在通用 `--force` 选项。

## 10. 物品、数据块和格式损坏

| 消息 | 触发条件与处理 |
| --- | --- |
| `A barrel contains an unknown or modified item, preserving the barrel` | 任意槽不是数量 1、仅 pages 标签的书与笔，整桶读取拒绝；不要改书、签名或混放物品 |
| `Expected a writable book` | 直接调用书解码传入其他物品 |
| `Writable book has no native pages field` | 无 pages 列表 |
| `Writable book contains no pages` | 页列表为空或无法作为字符串页列表读取 |
| `Writable book page exceeds the selected client-side limit` | 某页 UTF-8 超过 32,764 字节 |
| `Writable book payload exceeds the configured limit` | 编码总长或解码后负载超过调用限制，在线为 64 KiB |
| `Writable book pages are not valid Base64` | 拼接后不是可解码 Base64 |
| `Raw content block is outside the supported size` | encode 输入为空或超过 1 MiB |
| `Zstandard block compression failed` | ZstdException，查看原生库和 cause |
| `Stored content block is invalid or damaged` | 原始长度越界或存储哈希不同 |
| `RAW content block length differs` | RAW 字节数不等于 rawLength |
| `Decoded content block failed integrity verification` | 解码长度或原始内容哈希不同 |
| `Invalid Zstandard content block` | 原生解压报错 |
| `Incomplete content block` | EncodedBlock 构造器必需字段为 null，开发调用问题 |
| `Data range lies outside its book` | offset/length 越界或非正长，元数据与数据书不一致 |
| `Invalid content block header` | codec 不在 0/1、原始大小越界或范围数不在 1 至 128 |
| `Node identity differs from its metadata key` | Node 内 UUID 与 N/ 查找键不符 |
| `Invalid file node metadata` | size 负数，目录带文件属性或文件哈希形式非法 |
| `Unsupported archive layout or encoding parameters` | header 与当前固定容量、槽数、块大小或组边长不同 |
| `Invalid archive commit record` | 版本小于 1、描述槽非 1/2 或 hash 不为 64 位小写 hex |

出现真实数据校验错误时不要继续镜像、删除或回收。先保存完整世界副本和本地记录，再由开发者比对受影响记录与文件备份。

## 11. BinaryFormat 与 PagedIndex

| 消息 | 触发条件与处理 |
| --- | --- |
| `Metadata record is too large` | 编码后含校验超过 61,440 字节 |
| `Invalid metadata record length` | null、少于 40 或超过 61,440 字节 |
| `Metadata record checksum differs` | CAON 尾哈希不符 |
| `Unsupported archive record` | magic、version 或预期 type 不符 |
| `Trailing archive record bytes` | body 解析后仍有剩余字节 |
| `Malformed archive metadata` | body 解析触发参数或算术异常，原异常在 cause |
| `Metadata string exceeds its limit` | 写入 UTF-8 字符串大于 4,096 字节 |
| `Truncated metadata string` | 字符串声明长度与读到的字节数不等 |
| `Metadata count exceeds its bound` | 长度计数为负、越指定上限或超过剩余输入 |
| `Index key or inline value exceeds its bound` | 空键、键超过 2,048 UTF-8 字节或值超过 1,200 字节 |
| `Index depth exceeds its bound` | 点查达到 96 层仍有节点 |
| `Index scan depth exceeds its bound` | 前缀或全扫描达到 96 层 |
| `Index reference depth exceeds its bound` | 枚举页引用达到 96 层 |
| `Index update depth exceeds its bound` | 插入/修改递归达到 96 层 |
| `Index page checksum or length differs` | 页内容不符合 Ref 中完整记录长度和哈希 |
| `Invalid index page entry count` | 读页键数不在 1 至 5 |
| `Index keys are not ordered` | 空键或 Java 字符串顺序非严格递增 |
| `Invalid inline index value length` | 长度低于 -1、大于 1,200 或超过剩余字节 |
| `Invalid metadata reference` | Ref 缺地址、指向 origin、长度非法或 hash 形式错误 |

截断的数字字段会由 `EOFException` 等直接报错，无效 UTF-8 会由字符解码异常报错。页引用校验和内层 CAON 校验都存在，它们校验对象不同。

## 12. 独立辅助类的错误

本节主要供开发者直接调用 API 时使用。在线命令只使用 `ArchiveTree.validateName`、`BarrelAllocation.Role/Slot` 等局部能力，没有用辅助类替代在线实现。不要因辅助类支持某条路径就推断命令支持。

### 12.1 BarrelAddressing 与 BarrelAllocation

| 消息 | 条件 |
| --- | --- |
| `Barrel ID must be non-negative` | 负 ID |
| `Barrel position exceeds Minecraft block coordinates` | 换算相对 X 超出 int |
| `Position is outside the archive layout` | 逆映射的 x 负或 y/z 不在 0 至 7 |
| `An archive must include its origin barrel` | 分配表构造数量小于 1 |
| `Barrel allocation cannot shrink` | 数组分配表请求缩容 |
| `The requested barrel role cannot be assigned` | 给入口改角色，或 assign ORIGIN/FREE |
| `A referenced barrel cannot change role` | referenced 为真且改为另一角色 |
| `Only metadata and data barrels contain archive books` | allocate 请求其他角色 |
| `Expected 27 observed barrel slots` | 占用数组不是 27 位 |
| `No observed free slot is available in a barrel of role <role>` | 独立分配器没有找到角色和数组中空位 |
| `Unknown barrel ID <id>` | 数组访问 ID 越界 |
| `Invalid physical slot` | 桶号负数或槽不在 0 至 26，在线也使用这个校验 |

`barrelId(null)` 还会抛 `NullPointerException`。数学精确计算溢出可能直接抛 `ArithmeticException`。

### 12.2 ArchiveTree

| 消息 | 条件 |
| --- | --- |
| `An entry already exists at the directory destination` | 内存模型 mkdir 名称冲突 |
| `Invalid file size or SHA-256` | putFile 长度负、hash 为 null 或非 64 字符 |
| `Invalid file block reference` | putFile 的块偏移负或块长小于 1 |
| `File block references do not match its length` | 各块长度和不等于文件长度 |
| `A directory already exists at the file destination` | putFile 目标为目录 |
| `The archive root cannot be moved` | move 根 |
| `The archive root cannot be renamed` | rename 根 |
| `A directory cannot be moved into itself` | 循环移动 |
| `Rename destination already exists` | 内存模型重命名冲突 |
| `Upload destination is not a directory` | mergeFrom 目标非目录 |
| `File and directory conflict at <name>` | mergeDirectory 类型冲突 |
| `Parent directory does not exist` | requireDirectory 找不到目录或节点为文件 |
| `Archive path does not exist: <name>` | 内存模型找不到孩子 |
| `Archive root is missing` | 无 parentId 为 null 的节点 |
| `Archive path is invalid` | parentAndName 的绝对路径、空路径或向上越界 |
| `Archive tree header is invalid` | archiveId null、版本负或 entries 空 |
| `Archive entry is incomplete` | 节点 ID 或名字 null |
| `Archive root is invalid` | 根非目录或名称非空 |
| `Archive entry parent is missing or is a file` | 父不存在或非目录 |
| `Archive contains case-conflicting sibling names` | 同胞小写名称冲突 |
| `Archive entry ID does not match its index key` | Map key 与 Entry ID 不同 |
| `Archive must have exactly one root` | 根数量不为 1 |
| `Archive directory graph contains a cycle` | parent 图有环 |
| `Invalid block reference` | BlockReference 的块 UUID null、偏移负或长度小于 1 |

本类也复用 `Archive paths must be relative`、`Move destination already exists`、`The archive root cannot be deleted` 和 `Invalid archive entry name`。这些消息在前文已解释，但本类部分路径接受规则不同。

### 12.3 CommitCoordinator

| 消息 | 条件 |
| --- | --- |
| `An archive index root cannot be empty` | publish 空索引 |
| `Archive version changed before the transaction began` | expectedVersion 不匹配 |
| `Index root read-back failed` | 索引回读字节不同 |
| `Root descriptor read-back failed` | 写描述后对象不同 |
| `Commit record read-back failed` | 写提交后对象不同 |
| `Committed root descriptor does not match the commit record` | mount 描述版本或 hash 不匹配 |
| `Committed index root failed integrity verification` | 索引长度或 hash 不符 |
| `Invalid root descriptor` | RootDescriptor 必需字段、版本、0/1 编号、长度或 hash 长度非法 |
| `Invalid commit record` | CommitRecord 版本、0/1 编号或 hash 长度非法 |

`requireEqual(expected,actual,message)` 会用调用方传入的任意 message 抛错。在线 OnlineArchive 的描述编号与这个辅助类不同。

### 12.4 TransferJournal

| 消息 | 条件 |
| --- | --- |
| `Transfer journal directory cannot be a symbolic link` | 独立 journal 目录为符号链接 |
| `Transfer journal record is missing or unsafe` | `.task` 缺失、符号链接或非普通文件 |
| `Transfer journal record is truncated` | 外层少于长度字段加哈希 |
| `Transfer journal length is invalid` | 声明 body 长度与文件不一致或小于 1 |
| `Transfer journal checksum is invalid` | body 哈希错误 |
| `Unsupported transfer journal format` | CATJ magic 或 version 不符 |
| `Invalid transfer journal fields` | UUID 与文件名不符、数值负、状态越界或尾随字节 |
| `Invalid transfer journal values` | 解码时构造参数非法 |
| `Transfer journal string is too long` | 写入字符串超过 16 KiB |
| `Transfer journal string length is invalid` | 读取长度负、越上限或超过剩余字节 |
| `Invalid transfer task` | 构造 Task 的必需字段 null 或大小/进度/版本/时间负 |

## 13. 直接来自运行环境的失败

| 类别或典型异常 | 常见来源与处理 |
| --- | --- |
| Brigadier `CommandSyntaxException` | 引号未闭合或非法转义，按游戏命令字符串规则引用 |
| `NumberFormatException`、非法 UUID | 坐标、数量、任务 ID、被污染的本地目录名或元数据键 |
| `InvalidPathException` | 操作系统不接受路径或名称，包括 Windows 设备名等 |
| `NoSuchFileException` | binding、任务、源文件或恢复文件缺失 |
| `AccessDeniedException`、`FileSystemException` | 权限、杀毒、占用、只读目录、无效路径、系统限制或卷不支持所需选项 |
| `FileAlreadyExistsException` | 目标或创建临时目录/文件时出现竞态 |
| 磁盘空间不足相关 IOException | 暂存、下载、进度或所有权记录无法写入，不一定先达到软件预算 |
| `EOFException`、字符编码异常 | 元数据或 NBT 截断、无效 UTF-8 |
| `UncheckedIOException` | Files.walk/list 的惰性枚举过程中读取失败 |
| `ArithmeticException` | 精确加法、版本、偏移或大小计数溢出 |
| 越界、null、不可变集合参数异常 | 调用方违反 API 前置条件，或元数据未覆盖的异常形式 |
| `UnsatisfiedLinkError` | 平台/JVM 架构与内嵌 Windows x64 DLL 不符，或原生提取/加载失败 |
| `OutOfMemoryError` | JVM 或原生内存不足，完整桶同步、全局扫描、其他模组也可贡献 |
| Fabric/Mixin 加载失败 | MC、依赖、映射、混入方法或运行环境不兼容 |
| 连接被服务器/代理关闭 | 包长、NBT、规则、权限、保护或网络问题，检查两端日志 |

命令工作线程捕获 `Exception`，没有捕获所有 `Error`。严重 JVM 错误不保证出现统一聊天提示或完成恢复。配置处理器创建配置目录失败还会记录 `Could not create config directory <path>` 警告。

错误消息本身不形成稳定外部 API。源码变化时应同步更新本页，特别是新增拒绝条件、超时标签、恢复出口和默认资源限制。
