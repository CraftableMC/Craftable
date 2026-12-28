# 测试入口与职责

本地回归和显式诊断统一使用 [run.ps1](run.ps1)。测试要防住的错误、断言取舍及证据边界见[风险覆盖](coverage.md)；数据包重载操作见[夹具说明](datapacks/README.md)。

## 1. 运行入口

要求 Java 21。在仓库根目录用 PowerShell 运行：

```powershell
.\tests\run.ps1 -SelfTest                         # 入口判定与命名自检，不启动游戏
.\tests\run.ps1 -Group all -Offline               # 完整常规回归
.\tests\run.ps1 -Group baseline -Offline          # 单元测试、GameTest 和构建
.\tests\run.ps1 -Group inventory -Offline         # 背包、原版配方书与制作
.\tests\run.ps1 -Group planning -Offline          # 规划、数量/MAX、设置
.\tests\run.ps1 -Group settings -Offline          # 仅设置
.\tests\run.ps1 -Group knowledge -Offline         # 专服缓存预热与独立进程重启
.\tests\run.ps1 -Group remote -Offline            # 独立专服、真实客户端入服与重连
.\tests\run.ps1 -Group diagnostic -Diagnostic lease -Offline
.\tests\run.ps1 -Group diagnostic -Diagnostic timing -Offline
.\tests\run.ps1 -Group all -Offline -DryRun       # 只查看执行计划
```

省略 `-Group` 时运行 `unit`。只有本机已缓存依赖和游戏资产时才加 `-Offline`；首次准备环境请省略。各组串行执行，避免多个进程同时写入 `run/client` 或 `run/server`。客户端组会启动游戏、创建隔离测试世界并自动退出。

`all` 包含 baseline、inventory、planning，以及 knowledge 的 warmup 和 restart 两个进程。远端入服专项 remote 和可选诊断需要单独运行。planning 包含完整设置组及延期 MAX；settings 只运行设置，不能报告为完整 planning 通过。diagnostic 必须指定 lease 或 timing，其他组不接受 `-Diagnostic`。`-DryRun` 只打印计划，不执行测试。

CI 沿用 Gradle 标准 `build` 生命周期，当前[工作流](../.github/workflows/build.yml)执行 `./gradlew build`，包含标准 JUnit 测试。真实客户端、GameTest 和专服缓存专项由本地入口运行，CI 构建通过不代表这些专项已全部执行。

## 2. 分组与覆盖

下表中的 Gradle 参数用于说明脚本如何分发任务。本地运行仍从 `tests/run.ps1` 选择分组。脚本关闭 configuration cache；含 JUnit 的组使用 `cleanTest` 和 `--no-build-cache`，确保实际执行测试。

| 组 | Gradle 任务或参数 | 主要覆盖 | 证据边界 |
| --- | --- | --- | --- |
| unit | `cleanTest test` | 配置与模式、手势、预算、网络帧、快照接收、知识文件、翻译键/参数及纯 UI 几何 | 不验证真实菜单渲染、世界事务或局域网 |
| server | `runGameTestServer` | 扫描与菜单资源、递归规划、余料/容量、事务回滚、见证攻击、规则与预算、缓存 | 不验证客户端帧或多设备延迟 |
| inventory | `runClient -PcraftableClientSuite=inventory` | 目录预热、分类与筛选、轮播、左右键和连续制作、背包及工作台、模式切换、药水效果、缺料图、手选燃料和筛选、MAX、多订单、跨区块交付与换维度、满额恢复、备用预览和迟到回复 | 不代表所有装备操作或真实两机体验 |
| planning | `runClient -PcraftableClientSuite=planning` | 目录与调度、未知结论、Shift+C、搜索与收藏、分格和轮播、配方与材质选择、数量与 MAX、实际成本、见证确认、部分合成、双语界面和设置 | 不代表任意模组目录、硬件或网络条件 |
| settings | `runClient -PcraftableClientSuite=settings` | 导航、草稿与持久化、权威规则、白名单、专业页、双语排版和清理恢复 | 不包含延期 MAX 或完整 planning |
| diagnostic + lease | planning 加 `-PcraftableClientDiagnostic=lease` | 确认按钮的租约过期、同值续期和只读 MAX 等待 | 在租约场景后结束，不能作为 planning 全量证据 |
| diagnostic + timing | planning 加 `-PcraftableClientDiagnostic=timing` | 完整路线中的服务端审阅阶段计时 | 计时与日志有开销，不能作为无诊断性能样本 |
| knowledge | 两次 `runServer`，分别指定 `-PcraftableKnowledgePhase=warmup`、`restart` | 真实保存、独立 JVM 载入、首次缓存命中、实际重载、专服类加载和同玩家双单恢复 | 不代表不同硬件或全部 I/O 故障 |
| remote | `runClient -PcraftableClientSuite=remote` | 本机独立专服与客户端，首次可操作就开背包，查箱内材料、按 C、计时开工与暂停、断线重连后在另一台炉上指定煤炭烧石头，对照本地预览、专服审阅和实际收支 | 不覆盖跨机器延迟、账号认证或缓存重启 |
| baseline | `cleanTest test runGameTestServer build` | 无图形回归及 JAR 构建 | 不包含真实客户端或人工验收 |

knowledge 的 warmup 进程必须实际保存有效缓存。restart 启动前核对该文件的 SHA-256；进程中须在首次查询前已载入关系，首次查询命中且没有新增构建。每个进程还要在 PASS 后写出非空缓存。缓存失配可以被正确拒绝并重建，文件存在本身不能证明缓存有效。

remote 由[专服夹具](remote.gradle)在同一次构建中另起一个 JVM，复用 `runServer` 的启动参数。专服只监听 `127.0.0.1` 上的临时端口，使用独立配置和新世界。第一趟箱里有四块橡木木板。按 C 做出四根木棍后，保持背包打开，等材料更新后再按一次，累计得到八根。此后才加入粗铁和煤炭，关时间压缩，开一张铁锭单，用原版槽位暂停。客户端记下进度，断开后应清空。重连同一专服后，箱里改放两根竹子，旁边放好工作台。竹子直接做木棍应再得一根，累计九根。经竹块做木板的路线则应明确缺料。在另一台熔炉按指定燃料烧出石头后，核对重连收到的铁锭订单 ID、目标、状态和进度均与断开前一致。首次被拒会直接失败。

两次入服都在首次可操作时开背包，检查客户端每次只建一份静态目录、首次浏览复用目录、开背包前没有浏览授权。专服核对重连时沿用原配方索引，并在每次断开时检查箱子已空和木棍总数。客户端和专服必须在同一批次分别通过。

在客户端日志中找 `REMOTE_CLIENT preview`。`readyMs` 从获得操作权算到首次可以使用动态快照，同一背包第二次从上次交付算起。`verdictMs` 记录此后等两条做法都得出结论的时间，`elapsedMs` 是两段合计。这些都是客户端按 tick 观察的等待时间，包含网络和调度开销。`REMOTE_CLIENT delivered` 单独记录从按 C 到收到成功回包并看到木棍入包的耗时。

`LeaseReadinessScenario` 在相同资源身份下检查租约过期时禁用确认、同值续期后恢复，并覆盖只读 MAX 等待。真实 MAX 的排队、取消和非单调容量由 planning 的数量场景验证。MAX 检查同时保护新鲜授权的启用正例和当前 scope 内过期授权的禁用反例。

`inventory` 中的 `OrderCapacityScenario` 先只变名额，保持材料和详情页不变。`FallbackOrderScenario` 先收齐快照，再拦浏览续期，保留正常的审阅和确认。一个检查本地预览随名额更新，另一个检查本地预览暂不可用时能否按服务端回复继续。分别看 `ORDER_CAPACITY PASS` 和 `FALLBACK_ORDERS PASS`，整组还须有该组通过的记录。

## 3. 夹具职责

| 位置或入口 | 职责 |
| --- | --- |
| `src/test/java/org/craftablemc/craftable/` | JUnit 单元测试；配置、手势、状态生命周期、预算、编解码、快照、缓存及图形几何 |
| `src/main/java/org/craftablemc/craftable/` 下的 GameTest | 真实世界、菜单、权限、规划与事务验证，由 NeoForge 发现 |
| `src/integrationTest/java/org/craftablemc/craftable/` | 真实客户端与专服夹具，Gradle 源集为 `integrationTest`，不进入发布 JAR |
| `execution/DirectCraftingGameTests`、`menu/InventoryMenuGameTests`、`execution/MenuResourceGameTests` | 直接合成、真实菜单网格/光标/外部材料、结果格排除、模式切换与返还 |
| `execution/PlanningGameTests`、`TransactionGameTests`、`RandomGraphGameTests` | 递归与共享批次、需求缺口、守恒、容量、回滚及随机图 |
| `execution/DetailsGameTests`、`InteractionGameTests`、`PreviewGameTests`、`ContinuationGameTests` | 详情审阅、显式部分意图、单次令牌、重放/重入、规则与材料变化后的拒绝、同核续算 |
| `execution/SearchRegressionGameTests`、`AdmissionGameTests`、`CapacityDiagnosticGameTests` | 预算与准入、完整否定/未知边界、容量失败及合法替代路线 |
| `execution/BulkPlanningGameTests`、`WitnessAccountingGameTests`、`WitnessReviewGameTests` | 多批次、保守材料证书、真实来源与贡献、见证重放及共享预算 |
| `execution/StepLimitGameTests`、`WorldRulesGameTests`、`DirectPreparationGameTests` | 当前步数、四态部分规则、世界/个人交集、单白名单、真实规则同步及确认失效 |
| `environment/FurnaceScannerGameTests`、`execution/FurnaceChainGameTests`、`FurnaceJobsGameTests` | 原版炉准入、燃料和整链扣料、实际炉 tick、暂停、持久化、满包重试、退款与防重放 |
| `execution/FurnaceAdmissionGameTests`、`ConcurrentFurnaceJobsGameTests` | 同类工位择空、两人争用、满额拒绝、分单交付与经验、旧档和冲突隔离。故意注入的重复 ID、重复占用及非法进度各有一条隔离日志 |
| `execution/TimedOrderLimitGameTests` | 个人满额只影响本人、审阅后全服最后一席被占、实际开单和只准备木棍的区别、拒绝时不扣料 |
| `execution/ProducerRouteGameTests`、`DetailsGameTests` | 羊毛数量不足和重复染色、铁裤腿的直接炉路线、整批候选排序及详情草图 |
| `planner/MissingIdentityGameTests`、`network/BrowseTransferGameTests`、`recipe/KnowledgeGameTests` | 材料身份、实际快照发送与补传、静态关系和缓存边界 |
| `execution/PlanningTestSupport`、`TransactionTestSupport` | 包内玩家/会话清理、搜索与资源快照辅助，供 GameTest 共用 |
| `client/InventoryClientSmoke`、`client/RepeatCraftScenario` | 背包场景调度、菜单材料移动、迟到回复、连续按 C 和退出详情后长按不重发 |
| `client/recipebook/BookTabsChecks`、`client/recipebook/BookBrowsingChecks` | 分类布局、关键词搜索、翻分类页保留选择、创造目录顺序和可见配方的请求范围 |
| `client/recipebook/BookRotationChecks`、`client/recipebook/BookFilterChecks`、`client/recipebook/BookBadgeChecks` | 同一成品的不同做法、同组材质、可合成筛选、底色、角标、提示和旁白 |
| `client/FurnaceProgressScenario` | 铁锭按钮左键择优、计时加工、三种界面的进度和背包领取 |
| `client/ParallelOrderScenario`、`ChunkOrderScenario`、`OrderSnapshotChecks` | 两张订单在三种菜单中的显示、滚轮切换、远处区块停转时另开一单，以及独立构造的进度包边界 |
| `client/OrderCapacityScenario`、`FallbackOrderScenario` | 同页满额及恢复、备用审阅的提示和旁白、本地恢复、令牌过期、确认时满额、手动刷新和只扣一次 |
| `client/RecipeChoiceChecks`、`RecipeCardScenario` | 背包组核对浮窗拖动、背包输入隔离、工作站筛选、键鼠翻页和异步更新时的定位。规划组核对中英文提示、产物槽状态、材料备选、产量、单步耗时和燃料换算 |
| `client/StationTabsScenario` | 背包组用[工作站标签数据包](datapacks/README.md#工作站标签与配方分页)检查同一瓶药水的九种做法、标签滚动与配方翻页、改选酿造后的物品链和数据包恢复 |
| `client/PlanningClientSmoke` | planning 调度；按具名步骤等待就绪、分派场景、处理超时与清理 |
| `client/BrowsingScenario`、`BrowseSchedulingProbe`、`DiagnosticLifecycleScenario` | 浏览规则同步、任务公平性/提升、结论与诊断隔离、未知终止 |
| `client/PlanningReviewScenario`、`LeaseReadinessScenario`、`PersonalPreferenceLifecycleScenario` | 候选与权威审阅、完整/部分确认、租约就绪、个人偏好变化后的意图和令牌失效 |
| `client/PlanningQuantityScenario`、`DetailQuantityScenario`、`BulkQuantityScenario`、`DeferredMaximumProjectionScenario` | 数量/MAX、精确成本、容量非单调、排队取消、延期投影与实际大批交付 |
| `client/OutputVariantScenario`、`MixedMaterialScenario`、`GraphPresentationScenario`、`GraphRoutingScenario` | 最终材质、按钮显式颜色与真实帧像素、混合投入、同类显示合并、选择路径、连线几何及折叠恢复 |
| `client/PlanningPresentationScenario`、`PlanningClientFixture`、`ClientTestRun` | GUI 缩放、语言重载、刷新样本、输入/截图辅助及本次运行身份 |
| `client/SettingsScenario`、`SettingsStep`、`SettingsScenarioState` | 设置场景调度、具名等待步骤和一份会话状态 |
| `client/SettingsNavigationChecks`、`SettingsPersistenceChecks`、`SettingsRulesChecks` | 导航与末行布局、草稿/落盘/专业页互通、权威来源/序号/只读同步 |
| `client/SettingsWhitelistChecks`、`SettingsProfessionalChecks`、`SettingsProfessionalGuardChecks` | 名单父子草稿、搜索/二态、目录状态、精确 ID、Undo/Redo/Reset 和上下文失效拒写 |
| `client/SettingsPresentationChecks`、`SettingsCapture`、`SettingsFixture`、`SettingsUiAccess` | 真实字体与边界、渲染等待、截图、成功/异常恢复及窄范围 UI 适配 |
| `client/SnapshotResyncScenario` | 在真实请求、轮询、头/分块与解码链上注入停滞，验证有界恢复 |
| `recipe/ClientKnowledgeProbe`、`KnowledgeServerSmoke`、`execution/FurnaceRestartProbe` | 客户端目录样本与 knowledge 的预热、独立重启、重载和停服。两张订单分别在真实炉子上暂停，重启后核对 ID、进度及继续加工 |
| `client/RemoteClientSmoke`、`recipe/RemoteServerSmoke` | remote 的登录、预览、按键回包、重连和专服结算核对 |

表中 GameTest 包路径相对于 `src/main/java/org/craftablemc/craftable/`；客户端和专服夹具路径相对于 `src/integrationTest/java/org/craftablemc/craftable/`。精确失败风险和各夹具不能证明的范围见[覆盖核对](coverage.md)。

## 4. 结果与证据

任意一步失败立即停止。客户端使用带本次 UUID 的 `CLIENT_TEST START/PASS suite=… diagnostic=… run=…`；Gradle 与脚本检查身份、作用域、顺序、唯一性及失败优先。settings 使用 `CLIENT_SETTINGS PASS`，诊断使用 `CLIENT_DIAGNOSTIC PASS`，二者不得同时声称 `PLANNING_SMOKE PASS`。GameTest 和 knowledge 还须出现各自的完成标记。

运行前会归档已有 `latest.log`，随后只检查本次新日志。进程退出 0、缓存报告或单个 PASS 字样都不足以判定成功。

| 产物 | 位置 |
| --- | --- |
| 每步控制台与游戏日志 | `run/verification/<时间>-<组>/` |
| JUnit XML / HTML | `build/test-results/test/` / `build/reports/tests/test/` |
| 客户端截图 | `run/client/screenshots/` |
| knowledge 隔离存档 | `run/knowledgeServerSmoke/craftable-knowledge-smoke/` |
| remote 客户端与专服证据 | `run/verification/<时间>-remote/1-client.log` 和 `1-server.log`，构建过程见同目录的 `1-console.log` |
| remote 独立专服配置、世界与原始日志 | `run/remoteServerSmoke/<批次 UUID>/` |

这些生成物被 Git 忽略。截图会覆盖同名文件，需要留证时与同批日志一起归档。故障注入产生的预期 ERROR 应结合测试名和最终断言判断。

图形场景的截图包括 `graph-sibling-*`、`graph-sibling-routing-*`、`detail-refresh-tooltip.png`、`detail-quantity-three.png`，设置截图使用 `settings-*`。它们辅助检查材料数量、布局和提示；文件存在不等于画面正确，也不代替交互或多设备验收。

## 5. 验证边界

测试构造显式给出当前策略、步数、序号和见证参数。配置回归覆盖当前注册 spec 的默认值、非法值、数值/整表边界、显式空白名单和个人×世界 16 种模式组合。诊断缓存使用 `environment.diagnosticCacheTicks`，默认 5、范围 0–20，只影响只读诊断。

冻结时钟能验证功能和预算检查点，不能证明任意硬件都在给定毫秒数内完成。受控快照停滞、页面身份失效或异常清理能验证对应反例，不能直接代替真实 LAN 切换、多设备网络、文件监听或掉落实体体验。

Pre-M5 的人工与自动结果见[验收记录](../docs/development/18-pre-m5-acceptance.md)，调用链与生命周期证据见[代码质量审计](../docs/development/17-production-behavior-audit.md)。M5 的工作站、物品链、首次制作、指定燃料、多单和[备用预览](../docs/development/20-m5-acceptance.md#order-preview)见 [M5 验收与测试记录](../docs/development/20-m5-acceptance.md)。报告结果时写明本次实际运行的组、构建身份、失败和未覆盖范围。
