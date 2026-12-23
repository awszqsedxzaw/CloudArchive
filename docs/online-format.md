# 在线存储格式 1

本规范描述当前代码写出的格式。实现入口为 `BinaryFormat`、`PagedIndex`、`OnlineArchive`、`WritableBookCodec` 和 `MinecraftBookStore`。所有整数采用 Java DataInput/DataOutput 的大端编码。物品 NBT 自身遵守 Minecraft 1.20.1 NBT 格式。

本规范只定义当前版本，没有旧版本读取、参数自动迁移和格式升级流程。格式自洽不代表实际服务器会接受相应物品和网络帧。

## 1. 原始类型

| 记号 | 编码 |
| --- | --- |
| `u8` | 一个无符号字节 |
| `bool` | Java boolean，一个字节，写入 0 或 1 |
| `u16` | 两字节，无符号读取 |
| `i32` | 四字节有符号整数 |
| `i64` | 八字节有符号整数 |
| `f32` / `f64` | Java float/double，IEEE 754 |
| `UUID` | mostSignificantBits i64，随后 leastSignificantBits i64，共 16 字节 |
| `string` | i32 UTF-8 字节数，随后对应字节，不使用 Java modified UTF |
| `hash32` | 32 字节 SHA-256 二进制 |
| `hashText` | string，正常值为 64 字符小写十六进制 |
| `bytes` | i32 长度及原始字节，publication 中长度上限 61,440 |
| `nullableBytes` | bool 是否存在，为真则跟 bytes |

`BinaryFormat.string` 最多 4,096 UTF-8 字节，读入拒绝截断及无效 UTF-8。`count(input,maximum)` 除上限外还要求值非负且不超过剩余输入字节。它不是通用“集合元素个数”验证器。

## 2. 书与笔物品层

服务器存储物品为数量 1 的 `minecraft:writable_book`。物品自身的标签 compound 必须仅有 `pages` 一个 key，其值为字符串列表。不添加作者、标题、签名、lore、自定义标签或物品显示名。外层 ItemStack 的标准 id、Count、tag 结构仍由 Minecraft 序列化。

将完整 payload 使用标准 Base64 编码，按每页最多 32,764 UTF-8 字节切分，顺序写 `pages`。因为正常输出是 ASCII，字节数等于字符数。读时拼接各页后统一 Base64 解码，不要求独立每页可解码。

在线物品负载最大 65,536 字节。满书编码后为 87,384 个 ASCII 字符，写入 3 页，长度依次为 32,764、32,764、21,856。编码器对空负载会生成一个空字符串页，但主流程的数据范围非空，元数据至少 40 字节。

读取检查非空 pages 列表、逐页上限、编码总长上限、Base64 合法性与最终负载上限。没有把普通写书包的页数限额作为所有路径的约束。`WritableBookCodec.encode` 本身不检查 64 KiB，限制由调用方和读取器施加。

元数据采用下节 `CAON` 封装。数据书直接包含压缩或 RAW 块的一段或多段字节，没有额外 CAON 头。

## 3. CAON 记录封装

| 偏移 | 大小 | 内容 |
| --- | --- | --- |
| 0 | 4 | magic `0x43414F4E`，ASCII `CAON` |
| 4 | 2 | version，当前为 1 |
| 6 | 2 | type |
| 8 | 可变 | type 对应 body |
| 末尾 | 32 | 对 magic、version、type、body 的 SHA-256 |

总长度必须为 40 至 61,440 字节，包含校验。读时先验证长度和校验，再检查 magic/version/type，并要求 body 解码后没有多余字节。CAON 内可嵌套已封装的 CAON bytes，例如 publication 内的 descriptor 与 commit、索引叶值中的节点记录。

| type | 使用位置 | body |
| --- | --- | --- |
| 1 | 入口槽 0 | Header |
| 2 | 入口槽 1 或 2 | Descriptor |
| 3 | 入口槽 3 | Commit |
| 10 | 元数据书 | B+ 树页 |
| 20 | 索引内联值 | 文件或目录 Node |
| 21 | `C/barrels` 值 | i32 总桶数 |
| 22 | `D/` 值 | UUID |
| 23 | `U/` 值 | string 块键 |
| 30 | `B/` 值 | BlockHeader |
| 31 | `B/.../R/` 值 | Range |
| 42 | 本地 `publication` | Publication |
| 50 | 本地 `source` | 源路径和属性指纹 |
| 60 | 本地 `binding` | ArchiveBinding |
| 61 | 本地 `staging-state` | 玩家恢复状态 |

桶角色值不经过 CAON，直接为一个枚举字节。数据负载、所有权文本、下载进度文本和 `staging-original` 也不使用 CAON。type 42、50、60、61 是本地格式，不写进正常云端索引。

## 4. 物理布局和入口

完整编号公式见[设计约束](design.md)。物理地址为 `(barrelId i32, slot u8)`，barrelId 非负，slot 为 0 至 26。

入口桶 slot 0 保存 Header，slot 1/2 保存交替 Descriptor，slot 3 保存唯一 Commit。slot 4 至 26 不用于普通分配。入口桶应只保存格式所管理的物品，其余槽保持空，整桶读取仍检查其中每个非空物品。

### 4.1 Header

body 按以下字段顺序编码。

| 字段 | 类型 | 当前校验 |
| --- | --- | --- |
| archiveId | UUID | 存储区身份 |
| bookBytes | i32 | 必须为 65,536 |
| usedSlots | i32 | 必须为 27 |
| rawBlockBytes | i32 | 必须为 1,048,576 |
| groupEdge | i32 | 必须为 8 |

### 4.2 元数据页引用 Ref

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| barrelId | i32 | 必须大于 0 |
| slot | u8 | 0 至 26 |
| length | i32 | 完整 CAON 页记录长度，1 至 61,440，实际解码仍要求至少 40 |
| sha256 | hash32 | 完整页记录的 SHA-256，包含它自己的 CAON 尾校验 |

Ref 固定 41 字节。不能指向入口桶。构造时校验地址、长度及哈希形式，但不会在此读取桶角色表验证角色。

### 4.3 Descriptor

body 为 `archiveId UUID`、`version i64`、`root Ref`。根不能为空。完整记录为 105 字节。

### 4.4 Commit

body 为 `version i64`、`descriptor u8`、`hash hashText`。version 至少 1，descriptor 只能为 1 或 2，hash 为对应完整 Descriptor 记录的 SHA-256。完整记录为 117 字节。

首次初始化在 slot 2 写 version 1，之后交替。挂载必须要求 Header/Descriptor archiveId 相同，Descriptor/Commit version 相同，描述哈希与 Commit 相同。另一个描述不参与自动故障回滚。

## 5. B+ 树页 type 10

body 先为 `leaf bool`、`count u8`，然后按顺序写 count 项。

叶节点的每项为 `key string`、`valueLength i32`、`value bytes`。valueLength 为 -1 时表示墓碑，没有后续 value；0 表示零长度值。正常在线索引使用各类型的小记录或角色单字节。

内部节点的每项只有 `key string`，全部键之后紧跟 `count+1` 个 Ref。没有独立子节点数。没有 sibling/next-leaf 字段。

新写入页正常最多四键，五键会拆分；读取允许 1 至 5 键。键必须严格递增，顺序为 Java `String.compareTo`，不能用本地语言排序或 UTF-8 原始字节比较替代全部 Unicode 场景。写 API 限键 2,048 UTF-8 字节，读 string 原语最多 4,096 字节。内联值最多 1,200 字节。树操作深度上限 96。

删除保留键并把 value 写为墓碑，扫描跳过墓碑。当前没有合并或重平衡。页缓存最多 64 个，缓存键为完整 Ref。

## 6. 索引命名空间

| 键 | 值 |
| --- | --- |
| `N/<nodeUUID>` | type 20 Node |
| `D/<parentUUID>/<lowercaseName>` | type 22 子节点 UUID |
| `C/barrels` | type 21 总桶数 |
| `A/<barrelId十进制>` | 一个 byte，Role ordinal |
| `U/<fileUUID>/<offset十进制补齐20位>` | type 23 块键字符串 |
| `B/<rawSha256>/<rawLength十进制>` | type 30 BlockHeader |
| `B/<rawSha256>/<rawLength>/R/<rangeIndex补齐4位>` | type 31 Range |

UUID 使用 Java 标准带连字符小写字符串。目录键的名称经 `toLowerCase(Locale.ROOT)`，不做 Unicode 规范化。桶编号和长度不补零，文件偏移与范围序号用 `Locale.ROOT` 数字格式补零，以匹配扫描顺序。

`A/` 的 Role ordinal 固定为 `ORIGIN=0`、`METADATA=1`、`DATA=2`、`FREE=3`。在线保存非零桶的角色，不能出现 ORIGIN，记录必须覆盖 1 至总桶数减一。空闲桶显式记录 FREE。

### 6.1 Node type 20

依次为 `id UUID`、`parent UUID`、`name string`、`directory bool`、`size i64`、`sha256 string`。根 id 为全零 UUID，parent 同为全零，name 为空。目录 size 必须 0，sha256 为空。文件 size 非负，sha256 为小写 64 hex。

非根名称由 `ArchiveTree.validateName` 校验，具体字符规则见用户指南。目录项索引指向 Node，Node 内 ID 应与 N/ 键对应。完整文件 Node 记录为名称 UTF-8 字节数加 153，目录为加 89，最长合法名称在当前格式内可满足 1,200 字节内联值上限。

### 6.2 BlockHeader type 30

依次为 `codec u8`、`rawLength i32`、`rawHash hashText`、`storedHash hashText`、`rangeCount i32`。codec 0 为 RAW，1 为 ZSTANDARD。rawLength 为 1 至 1 MiB，rangeCount 为 1 至 128。没有独立 storedLength 字段，存储长度为全部范围 length 之和。

原始长度和哈希共同组成块键。文件 U/ 值按逻辑偏移指向块键，不另存全局拼接流偏移，也不存文件内部分块子范围。一个 U/ 项引用整个独立块。

### 6.3 Range type 31

依次为 `barrelId i32`、`slot u8`、`offset i32`、`length i32`。slot 必须合法，读取实际数据时要求 offset 非负、length 至少 1、范围不越书负载边界。范围按序号顺序拼接为 stored bytes。

## 7. 数据负载

文件从自身起点以最多 1 MiB 原始块切分，最后一块可短。Zstandard 使用 level 3，压缩结果严格短于原字节才保留，否则 RAW。不同文件没有共享压缩上下文，但独立块的存储字节可以打包在同一本数据书中。

数据书最多 64 KiB，一个块可分散到多个范围或多本书。块数据顺序拼接后验证 storedHash，再解码并验证 rawLength 和 rawHash。整文件再按 U/ 顺序累计长度并验证文件 sha256。空文件没有 U/，sha256 为 SHA-256 空序列。

新发布不原地更改已提交书。一个书中只要有任何活跃范围，就不能作为整本回收。格式允许书内空洞，当前没有在线压缩整理实现。

SHA-256 在这里用于意外损坏与一致性检查，没有密钥、签名或服务器认证，不能防止能同时改写内容与元数据的攻击者。

## 8. 本地发布与源记录

### 8.1 Publication type 42

依次为 `archiveId UUID`、`descriptor bytes`、`commit bytes`、`previousCommit nullableBytes`、`previousDescriptor nullableBytes`。descriptor 和 commit 是完整封装记录。初始化的 previousCommit 为 null，旧非活动描述可能为 null。

暂存书文件保存裸 payload，publication 引用目标描述和提交，不在内部逐本列举，书集合来自同目录 `book-*`。`publication` 的存在定义在线任务是否出现在 `pendingTasks`。

### 8.2 Source type 50

依次为 `absoluteSourcePath string`、`fingerprint string`。没有单独 sourceSha256 字段。fingerprint 为 `OnlineArchive.snapshot` 计算的根及清单属性哈希。哈希输入先为根记录，再按 Java 字符串自然顺序遍历 TreeMap 中的相对路径，将每个条目记录连续追加后取 SHA-256。各片段 UTF-8 编码，布尔使用 Java `true/false`，数字使用十进制。

```text
rootRecord =
  absoluteNormalizedRoot + NUL
  + isDirectory + NUL
  + rootLastModifiedTime.toString() + NUL
  + String.valueOf(rootFileKey)

entryRecord =
  relativePathWithForwardSlashes + NUL
  + isDirectory + NUL
  + (isDirectory ? 0 : fileSize) + NUL
  + lastModifiedTime.toMillis() + NUL
  + String.valueOf(fileKey) + LF
```

根记录与首条目之间没有额外 LF。目录源的根不属于 entries，单文件源包含 basename 对应的一个 entry。fingerprint 不包含各文件完整内容哈希，也不形成稳定跨文件系统身份。文件实际内容哈希在读块时计算。

### 8.3 所有权

每条所有权文件名与 `book-*` 一致，内容为完整 payload SHA-256 的 ASCII hex。没有 CAON 头、换行或数字长度。回收仍要验证当前根的无引用性，拥有哈希记录不意味着书可以立即删除。

## 9. 绑定与玩家状态

### 9.1 Binding type 60

依次为 `server string`、`player UUID`、`dimension string`、`x i32`、`y i32`、`z i32`。

### 9.2 StagingState type 61

依次编码以下字段。

| 字段 | 类型 |
| --- | --- |
| binding | i32 长度，再跟完整 type 60 记录 |
| originalHash | hashText |
| savedDimension | string |
| savedX、savedY、savedZ | 三个 f64 |
| savedYaw、savedPitch | 两个 f32 |
| selectedSlot | i32 |
| flying | bool |
| candidateCount | i32，读入限制 1 至 8 |
| candidates | candidateCount 个 hashText |

读取 binding 的长度上限为 16 KiB，整体仍受 CAON 最大值限制。候选哈希对完整序列化 ItemStack NBT 计算，包含原物品、空栈和允许中间栈的去重集合。

`staging-original` 是完整 ItemStack 原生 NBT 的未压缩流，不用 CAON。先由 type 61 中 originalHash 校验，再用 `NbtIo.read` 读回，重建 ItemStack。

## 10. 下载进度

文件临时名为 `<destinationName>.cloudarchive-<fileUUID>.part`，身份文本在旁边追加 `.resume`。身份 UTF-8 文本无额外封装，内容为 `archiveUUID/fileUUID/size/sha256`，无换行。

目录临时名为 `<destinationName>.cloudarchive-<directoryUUID>`，它没有独立目录进度 manifest。各子文件使用相同文件级临时逻辑。

## 11. 独立 TransferJournal 格式

此格式只由独立辅助类读写，不是 OnlineArchive 的 publication 格式，正常命令不会创建 `.task`。

外层为 `bodyLength i32`、`body bytes`、`SHA256(body) hash32`，长度必须与实际文件总长减 36 一致。body 按下列顺序。

```text
magic i32 = 0x4341544A
version u16 = 1
taskId UUID
archiveId UUID
startVersion i64
dimension string
originX i32
originY i32
originZ i32
targetPath string
sourcePath string
sourceSize i64
sourceModifiedMillis i64
sourceSha256 string
confirmedItems i32
confirmedBytes i64
state u8
```

该类有自己的字符串函数，上限 16 KiB，UTF-8 解码行为也不等同于 BinaryFormat 的严格解码。state 为开发指南列出的七个枚举序号 0 至 6。Task UUID 必须与文件名匹配，版本、源大小和进度非负，构造器另检查修改时间非负及必要字段非 null。

不要将它与在线日志混读。`CommitCoordinator` 的独立 Backend 则没有指定磁盘字节格式。
