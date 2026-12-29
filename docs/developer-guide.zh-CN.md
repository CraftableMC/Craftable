# 开发指南

[English](developer-guide.en.md) · [文档导航](README.md) · [用户指南](user-guide.zh-CN.md) · [开发资料索引](development/README.md)

本页帮助贡献者建立环境、找到代码职责，并在修改时守住安全边界。详细设计、实现细节及历史验收分别链接到开发资料。

## 1. 环境与构建

- Java 21 JDK。
- 当前目标是 Minecraft 1.21.1、NeoForge 21.1.235；版本以 [gradle.properties](../gradle.properties) 为准。
- 使用仓库自带的 Gradle Wrapper，无须另外安装 Gradle。Wrapper 版本由 [配置文件](../gradle/wrapper/gradle-wrapper.properties) 固定；工具链、依赖和源集由 [build.gradle](../build.gradle) 定义。

在仓库根目录构建：

```text
# Windows PowerShell
.\gradlew.bat build

# Linux / macOS
./gradlew build
```

产物位于 `build/libs/`。首次准备依赖和游戏资产需要网络；只有缓存齐全时才适合离线运行。不要把构建产物、开发世界或缓存提交到源码树。

IDE 中以 Gradle 项目导入仓库，并使用 Java 21。

## 2. 源码布局与模块职责

| 位置 | 负责内容 | 边界 |
| --- | --- | --- |
| `src/main/java/` | 模组实现和由 NeoForge 发现的 GameTest | 不反向依赖 integrationTest；专服不加载客户端渲染类 |
| `src/main/resources/` | 模组元数据、语言和窄范围 Mixin 配置 | 不把整个生产根包声明为 Mixin 包 |
| `src/test/` | JUnit 单元测试 | 不以纯模型检查替代真实菜单、事务或联网验收 |
| `src/integrationTest/` | 真实客户端、专服联机与缓存重启夹具 | 独立源集，不进入发布 JAR |
| `tests/` | 回归入口、覆盖边界及数据包夹具说明 | 测试命令与分组只在这里维护 |

各模块现在的分工见[技术架构](development/02-architecture.md)。要查一处改动会影响哪些调用，可以参考 [Pre-M5 代码质量审计](development/17-production-behavior-audit.md)。

| 职责 | 入口 | 状态所有权与线程 |
| --- | --- | --- |
| 环境发现 | [EnvironmentScanner](../src/main/java/org/craftablemc/craftable/environment/EnvironmentScanner.java) | 服务端游戏线程发现已加载、可用且有权限的来源；活端点不交给客户端 |
| 配方知识 | [CraftingRecipes](../src/main/java/org/craftablemc/craftable/recipe/CraftingRecipes.java) | 两端各自拥有单代静态目录，仅服务端持久化静态关系；异步知识 I/O 只接收不可变快照，并拒绝旧代写回 |
| 共用规划核心 | [CraftSearch](../src/main/java/org/craftablemc/craftable/planner/CraftSearch.java)、[ResourceLedger](../src/main/java/org/craftablemc/craftable/planner/ResourceLedger.java) | 按同一份输入核对材料和产物，规划核心不引用客户端类 |
| 客户端计算与显示 | [ClientBrowsePlanner](../src/main/java/org/craftablemc/craftable/client/recipebook/ClientBrowsePlanner.java)、[ClientRecipeStatusStore](../src/main/java/org/craftablemc/craftable/client/recipebook/ClientRecipeStatusStore.java) | 客户端线程拥有任务、累计额度及动态结果；缓存和图投影不是执行授权 |
| 权威审阅与提交 | [CraftingService](../src/main/java/org/craftablemc/craftable/execution/CraftingService.java)、[CraftWitnessValidator](../src/main/java/org/craftablemc/craftable/execution/CraftWitnessValidator.java)、[CraftingTransaction](../src/main/java/org/craftablemc/craftable/execution/CraftingTransaction.java) | 服务端游戏线程在提交前复验。即时制作同步交付，计时加工先扣料建单，随后由订单管理进度和交付 |
| 计时加工 | [FurnaceJobs](../src/main/java/org/craftablemc/craftable/execution/FurnaceJobs.java)、[TimedOrder](../src/main/java/org/craftablemc/craftable/execution/TimedOrder.java)、[TimedOrderStore](../src/main/java/org/craftablemc/craftable/execution/TimedOrderStore.java)、[ProcessingStations](../src/main/java/org/craftablemc/craftable/execution/ProcessingStations.java)、[TimedOrderProgress](../src/main/java/org/craftablemc/craftable/execution/TimedOrderProgress.java) | `FurnaceJobs` 负责开工、推进和结算。其余四类依次负责订单校验、存档与隔离、工位选择、本人进度同步。 |
| 短期会话与网络 | [CraftingSessions](../src/main/java/org/craftablemc/craftable/execution/CraftingSessions.java)、[CraftablePayloadHandlers](../src/main/java/org/craftablemc/craftable/network/CraftablePayloadHandlers.java) | 分别拥有序号/令牌/来源绑定和网络交接；世界读写回到服务端游戏线程 |
| 配置与界面 | [ConfigSettings](../src/main/java/org/craftablemc/craftable/config/ConfigSettings.java)、[CraftableSettingsScreen](../src/main/java/org/craftablemc/craftable/client/CraftableSettingsScreen.java) | 配置以注册的 spec 为准。普通页只改草稿，远端规则取自当前服务端快照 |

<a id="identity"></a>

### 组织身份与兼容边界

项目以 CraftableMC 名义维护，Maven group 为 `org.craftablemc`，Java 包根为 `org.craftablemc.craftable`。模组 ID 和资源命名空间仍为 `craftable`，模组元数据名称为 Craftable；游戏内功能名为“配方书”（英文 Recipe Book）。

两个 Mixin 配置分别限制在 `client.mixin`、`menu.mixin`。更改包结构时，一起检查主类、Mixin 声明、反射字符串、测试发现和源码链接；用干净构建后的 JAR 和 IDE 输出确认没有旧类残留。

开发构建不保留旧 Java 包、配置格式或调用签名的兼容层；如果已经依赖旧包名，要更新导入后重新编译。改动结构时同步更新实际调用与当前测试，不以默认参数掩盖缺少的规则输入。Java 包调整不应顺带改动模组 ID、存档或配方 ID。

## 3. 修改时要保留的检查

当前[网络协议](../src/main/java/org/craftablemc/craftable/network/CraftablePayloads.java)为 **23**，两端应使用同一构建。[加工进度包](../src/main/java/org/craftablemc/craftable/network/FurnaceProgressPayload.java)只发给订单所有者，每次替换本人最多 8 单的列表，空列表清除显示。接收时核对连接和接收者当前维度，手动切换后按订单 ID 保持选择。进度包不包含工位坐标，也不授予执行权限。

做法和投入分开记录。每个请求最多指定 32 项投入，按生产路径、所属配方、用途和槽号区分。目前只开放[燃料选择](development/19-m5-implementation-plan.md#fuel)。搜索、MAX、部分准备和服务端复验都要遵守该步的指定。同单余热足够就不添燃料。缺料图里试分的燃料只用于说明，不能据此扣料或授权制作。

“仅显示已有燃料”只按当前授权快照筛选显示，保留“自动”和指定项。库存未知时保留全部候选。现货数量尚未扣除其他步骤的用量，不能用来判定整单可行。切换筛选不改请求或“仅当前环境”的状态。

- [配方书](development/22-pre-m6-recipe-book.md)按物品和组件区分成品。先按搜索词、收藏和可合成条件筛选，再合并同组配方。翻分类页要保留选中的分类、配方页和请求范围。
- 点击、快捷键和提示以最后画出的成品为准。按钮换了内容，等新成品画出来再接受操作。用铁锭检查左键的两种情况，选中烧炼时打开详情，选中铁块分解时用合成格。只有普通合成时，左键仍按轮播到的配方处理。
- 配方书按钮的悬停提示只显示物品本身的信息。合成状态看底色和[右上角标记](user-guide.zh-CN.md#配方颜色与右上角标记)。旁白保留状态、单次产量和操作说明。刷新时可以保留旧底色，旁白不能再读上次的失败原因。
- 客户端只提交意图和只读见证，不能指定世界写入、槽位修改或授权产量。服务端重新检查真实来源、权限、配方、材料新鲜度、余料，并按交付方式核验容量。本地可行结果不能替代这些检查。
- 区分能做、已证实做不了和暂时无法确定。搜索被截断、预算耗尽或客户端报告失败，都不能证明缺料，也不能据此执行部分合成。还没算出确切上限时，只能把已验证的可行数量作为下界。
- 普通单次制作不会失败后自动消耗一部分材料。部分制作须有明确意图，并经过服务端规则与个人收紧的交集；完整见证路径不能通过降级或省略字段绕过验证。
- 本地预览使用有效的浏览租约。暂时拿不到本地结果时，打开详情或手动刷新可以单独请求服务端审阅当前方案。备用结果只对本次菜单、意图和资源版本有效。本地恢复后放弃旧回复，超时后由玩家刷新。不能据此轮询候选或 MAX。
- 审阅令牌短期有效，只能用一次，不预留材料、工位或名额。审阅后别人可能先开工，提交前仍须复验。
- 即时制作先模拟扣料，按主背包腾出空间后的净交付量核验容量。主产物必须入包，余料默认也要装下。只有世界允许且个人未禁止时，才可丢出溢出的余料。扣料、入包和生成掉落实体在同一事务内完成。
- 预览和审阅不占工位。提交时在当前获准访问的同类工作站里找可用的一台，遇到忙碌、停转或已被订单占用的就继续找。每单每种计时能力绑定一台，按维度、位置、能力和方块实体身份复验。所有绑定一起生效，失败时补偿本次扣料。工位暂不可用、订单满额和建单失败分别报告。
- 关闭时间压缩且整链含计时步骤时，开工前用空的 36 格主背包做两次独立模拟。一次试装成品和全部余料，另一次试装退料时要返还的全部材料和燃料。任一批装不下就拒绝开工。收料事务扣料并保存订单，不预占背包空间。
- 计时订单以 `TimedOrder.id` 区分，`owner` 只标归属。旧档已有这两个字段。加载时允许同一玩家有多单，隔离重复 ID 和未完工订单间的工位冲突。单内串行，分站的多单可以同时推进，不共享余热或结算。暂停时保留原工位，完工或转退料时释放。
- 开新单时检查本人 8 单、全服 64 单的上限，结算前都占名额。以这次实际要提交的步骤为准。即时制作和不含计时步骤的部分准备不占名额。进度包最多显示 8 单，不能据此截断存档或停止结算已收料的订单。
- 发现损坏的单条记录时，服务端隔离原记录，继续结算能核实的订单，暂停全服新计时订单。整个列表无法安全读取时保留原数据并暂停处理。请先备份存档，结合日志核查，避免直接删单造成损失。
- 交付时重新检查所有者当前主背包空间。成品和余料一起交付，退料则一次退回全部实收投入。两者都不允许掉落。装不下的单保留重试，继续检查其他订单。成功后先移除该单，再通知和发放适用的经验。详见 [ADR-0012](development/adr/0012-timed-processing-and-station-reservations.md)。
- 提交失败时先清理本次生成的掉落实体，再恢复本次提取的材料。交付成功后，通知或统计失败不能触发退款或重复发放。不承诺回滚任意第三方钩子的外部副作用。
- 时间、状态、步骤、字节和内存限制互相独立。调高步骤上限不会增加计算预算。暂停、续租或取消后重开都不能重置累计消耗。分时执行只能在检查点让出线程，无法中断正在进行的原版调用。
- 配方书、详情图与材料合并只是显示投影，不得改变真实需求路径、精确组件、来源或消耗。没有明确执行契约的第三方来源、机器或便携内容不自动启用。
- 详情层拦截父菜单输入。拖动由按下时所在的浮窗或画布处理，直到松开。换做法只更新预览，候选探测只更新对应行。收起浮窗后重新预览已选路线，不能沿用探测结果、旧授权或先前排队的点击。

相关约束见[规划与执行语义](development/03-planner-semantics.md)、[客户端规划](development/14-m4-implementation.md#browsing)和[兼容与配置](development/04-compatibility-and-config.md)。

## 4. 配置、取消与失效

普通页和专业页展示的是同一套配置，共用已注册的定义、默认值、校验和保存逻辑。部分合成模式和配方 ID 白名单由服务端管理。个人设置只能收紧世界规则，仍用同一张白名单，不能另加隐式许可。

普通页完成时校验并只保存已改项，取消只放弃其草稿，不撤销专业页已保存的更改。
每次写入世界规则前，都要确认当前是未开放 LAN 的单人世界，且 SERVER 配置已加载。保存、撤销、重做、重置和延迟回调都要检查，光把控件变灰还不够。专业页沿用原生的即时写入和撤销行为。

还没收到服务器发来的规则时，保留未同步状态，不能用本地 SERVER 配置代替。
租约与浏览快照须来自同一次捕获的规则值；静态知识与玩家资源、许可和执行令牌分开。

登录事件触发时，客户端还没收到本次连接的配方。收到配方后，在客户端线程利用加载世界的时间分片整理目录和生产关系。来不及建完就沿用正常浏览预算续建，不等包，不提前查库存。服务端在启动和全量重载时建索引，玩家加入时复用。首次浏览仍须核对目录指纹、资源版本和租约。详见[预热与首次制作的复测](development/20-m5-acceptance.md#m5-cold-start)。
重载、规则/材料/容量改变、换菜单、断线或换世界时，各状态所有者负责清理自己的派生证据。菜单变化只清派生状态。取消会丢弃旧排队意图与迟到回复，但不追溯撤销已发往服务端的提交。

控件身份、延迟滑块提交、界面排版和保存门禁的细节见[设置界面维护](development/04-compatibility-and-config.md#settings-ui-maintenance)。

## 5. 验证与问题定位

本地自动回归与显式诊断的唯一推荐入口是 `tests/run.ps1`。分组、参数、真实执行证据和本地日志位置在[测试说明](../tests/README.md)维护；断言要保护的风险见[覆盖边界](../tests/coverage.md)，数据包操作见[夹具说明](../tests/datapacks/README.md)。

CI 使用标准 Gradle `build` 生命周期，包含标准单元测试，但不隐式启动真实客户端、GameTest 或专服缓存专项。缓存命中或构建成功，不等于所有专项已实际执行；过滤测试和诊断不能报告成全量通过。

按改动影响选择回归。例如，改整链步数不能只测配置读写，还要验证客户端与服务端规划、见证、显示投影、解码和内存限制。计时诊断有额外开销，不能用带诊断通过代替关闭诊断后的常规结果；性能改动要区分首次冷路径和已有结果复用。

提交修改时说明实际运行的组、结果与未覆盖范围。发现真正行为缺陷时，将它与等价重构分开，并补能失败的反例。构建身份、失败和人工结果按各批实际范围记入对应的验收文档，可参考 [M5 验收](development/20-m5-acceptance.md)。`run/`、`logs/` 中的本地证据不默认是仓库附件，也不得未经授权上传玩家存档或私有信息。

## 6. 贡献与文档维护

- 修改前先看相关设计，弄清哪个模块负责维护这份状态。不同时间点的安全检查各有用途，不能只为了去重就合并。也别为了测试暴露私有入口或引入一整套通用框架。
- 删除看似没用的代码前，先查清调用链。事件订阅、Mixin 和网络处理器可能由框架直接调用，搜不到普通 Java 调用也可能在用。
- 现行设计有变化就更新原文。计划和已实现的行为分开写，验收记录保留所测构建和实际遇到的失败。ADR 和历史记录保留当时的语境。
- 公开指南的中英文一起改。测试命令统一维护在[测试说明](../tests/README.md)里，其他开发资料见[开发资料索引](development/README.md)。
- 代码、素材和依赖须有适用授权并保留声明。项目使用定制的 [CraftableMC Community License](../LICENSE)（[中文译文](../LICENSE.zh-CN)）。

<a id="code-comments"></a>

### 代码与测试注释

- 重要注释用中英文写在一起，说明职责、副作用、线程与状态归属、预算、取消和失败处理。方法内部的关键步骤也适用。显而易见的代码和普通 getter 不必逐行解释。
- 测试注释重点解释为什么选这个反例、哪种错误会使它失败，以及使用的输入、时钟或隔离条件不能证明什么。简单输入输出断言不必双写，英文方法名、失败消息及稳定日志标记不为双语化改名。
- 只改注释时，确认程序行为没有变化。
