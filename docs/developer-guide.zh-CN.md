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
| `src/main/java/` | 模组实现及沿 NeoForge 发现的 GameTest | 不反向依赖 integrationTest；专服不加载客户端渲染类 |
| `src/main/resources/` | 模组元数据、语言和窄范围 Mixin 配置 | 不把整个生产根包声明为 Mixin 包 |
| `src/test/` | JUnit 单元测试 | 不以纯模型检查替代真实菜单、事务或联网验收 |
| `src/integrationTest/` | 真实客户端与专服缓存夹具 | 独立源集，不进入发布 JAR |
| `tests/` | 回归入口、覆盖边界及数据包夹具说明 | 测试命令与分组只在这里维护 |

主要代码入口如下。完整关系见[技术架构](development/02-architecture.md)和[代码质量审计](development/17-production-behavior-audit.md)。

| 职责 | 入口 | 状态所有权与线程 |
| --- | --- | --- |
| 环境发现 | [EnvironmentScanner](../src/main/java/org/craftablemc/craftable/environment/EnvironmentScanner.java) | 服务端游戏线程发现已加载、可用且有权限的来源；活端点不交给客户端 |
| 配方知识 | [CraftingRecipes](../src/main/java/org/craftablemc/craftable/recipe/CraftingRecipes.java) | 两端各自拥有单代静态目录，仅服务端持久化静态关系；异步知识 I/O 只接收不可变快照，并拒绝旧代写回 |
| 同核规划 | [CraftSearch](../src/main/java/org/craftablemc/craftable/planner/CraftSearch.java)、[ResourceLedger](../src/main/java/org/craftablemc/craftable/planner/ResourceLedger.java) | 在冻结输入上计算，守恒输入与产物；核心不引用客户端类 |
| 客户端计算与显示 | [ClientBrowsePlanner](../src/main/java/org/craftablemc/craftable/client/recipebook/ClientBrowsePlanner.java)、[ClientRecipeStatusStore](../src/main/java/org/craftablemc/craftable/client/recipebook/ClientRecipeStatusStore.java) | 客户端线程拥有任务、累计额度及动态结果；缓存和图投影不是执行授权 |
| 权威审阅与提交 | [CraftingService](../src/main/java/org/craftablemc/craftable/execution/CraftingService.java)、[CraftWitnessValidator](../src/main/java/org/craftablemc/craftable/execution/CraftWitnessValidator.java)、[CraftingTransaction](../src/main/java/org/craftablemc/craftable/execution/CraftingTransaction.java)、[FurnaceJobs](../src/main/java/org/craftablemc/craftable/execution/FurnaceJobs.java) | 服务端游戏线程在提交前复验。即时制作同步交付，计时加工先扣料建单，随后由订单管理进度和交付 |
| 短期会话与网络 | [CraftingSessions](../src/main/java/org/craftablemc/craftable/execution/CraftingSessions.java)、[CraftablePayloadHandlers](../src/main/java/org/craftablemc/craftable/network/CraftablePayloadHandlers.java) | 分别拥有序号/令牌/来源绑定和网络交接；世界读写回到服务端游戏线程 |
| 配置与界面 | [ConfigSettings](../src/main/java/org/craftablemc/craftable/config/ConfigSettings.java)、[CraftableSettingsScreen](../src/main/java/org/craftablemc/craftable/client/CraftableSettingsScreen.java) | 注册 spec 是唯一真值；普通界面只有有界草稿，远端规则只来自当前权威快照 |

<a id="identity"></a>

### 组织身份与兼容边界

项目以 CraftableMC 名义维护，Maven group 为 `org.craftablemc`，Java 包根为 `org.craftablemc.craftable`。模组 ID 和资源命名空间仍为 `craftable`，模组元数据名称为 Craftable；游戏内功能名为“配方书”（英文 Recipe Book）。

两个 Mixin 配置分别限制在 `client.mixin`、`menu.mixin`。更改包结构时，一起检查主类、Mixin 声明、反射字符串、测试发现和源码链接；用干净构建后的 JAR 和 IDE 输出确认没有旧类残留。

开发构建不保留旧 Java 包、配置格式或调用签名的兼容层；如果已经依赖旧包名，要更新导入后重新编译。改动结构时同步更新实际调用与当前测试，不以默认参数掩盖缺少的规则输入。Java 包调整不应顺带改动模组 ID、存档或配方 ID。

## 3. 修改时必须保留的安全合同

- 客户端只提交意图和只读见证，不能指定世界写入、槽位修改或授权产量。服务端重新检查真实来源、权限、配方、材料新鲜度、余料，并按交付方式核验容量。本地可行结果不能替代这些检查。
- 区分能做、已证实做不了和暂时无法确定。搜索被截断、预算耗尽或客户端报告失败，都不能证明缺料，也不能据此执行部分合成。还没算出确切上限时，只能把已验证的可行数量作为下界。
- 普通单次制作不会失败后自动消耗一部分材料。部分制作须有明确意图，并经过服务端规则与个人收紧的交集；完整见证路径不能通过降级或省略字段绕过验证。
- 审阅令牌是一次性的短期判据，不是材料预留或跨时间可执行计划。审阅时与提交前的复验分别保护不同时间边界，不能为了去重合并掉。
- 即时制作先模拟扣料，按主背包腾出空间后的净交付量核验容量。主产物必须入包，余料默认也要装下。只有世界允许且个人未禁止时，才可丢出溢出的余料。扣料、入包和生成掉落实体在同一事务内完成。
- 关闭时间压缩且整链含计时步骤时，开工前用空的 36 格主背包做两次独立模拟。一次试装成品和全部余料，另一次试装退料时要返还的全部材料和燃料。任一批装不下就拒绝开工。收料事务扣料并保存订单，不预占背包空间。
- 完工时按当时的主背包空间重新检查，成品和余料一起交付。若改为退料，则一次退回全部投入。空间不足就保留整单，腾出空间后自动重试。两种交付都不允许掉落。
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
重载、规则/材料/容量改变、换菜单、断线或换世界时，各状态所有者负责清理自己的派生证据。菜单变化只清派生状态。取消会丢弃旧排队意图与迟到回复，但不追溯撤销已发往服务端的提交。

控件身份、延迟滑块提交、界面排版和保存门禁的细节见[设置界面维护](development/04-compatibility-and-config.md#settings-ui-maintenance)。

## 5. 验证与问题定位

本地自动回归与显式诊断的唯一推荐入口是 `tests/run.ps1`。分组、参数、真实执行证据和本地日志位置在[测试说明](../tests/README.md)维护；断言要保护的风险见[覆盖边界](../tests/coverage.md)，数据包操作见[夹具说明](../tests/datapacks/README.md)。

CI 使用标准 Gradle `build` 生命周期，包含标准单元测试，但不隐式启动真实客户端、GameTest 或专服缓存专项。缓存命中或构建成功，不等于所有专项已实际执行；过滤测试和诊断不能报告成全量通过。

按改动影响选择回归。例如，改整链步数不能只测配置读写，还要验证客户端与服务端规划、见证、显示投影、解码和内存限制。计时诊断有额外开销，不能用带诊断通过代替关闭诊断后的常规结果；性能改动要区分首次冷路径和已有结果复用。

提交修改时说明实际运行的组、结果与未覆盖范围。发现真正行为缺陷时，将它与等价重构分开，并补能失败的反例。构建身份、失败和人工结果按各批实际范围记入对应的验收文档，可参考 [Pre-M5 验收](development/18-pre-m5-acceptance.md)。`run/`、`logs/` 中的本地证据不默认是仓库附件，也不得未经授权上传玩家存档或私有信息。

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
