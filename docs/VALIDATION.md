# 验证记录

## 1.1.1-SNAPSHOT：Java 25 异步可见性与远景首包修复

验证日期：2026-11-20。使用 Java 25.0.2，`mvn -o verify -q` 构建和 65 项测试通过，0 失败/错误；包括快照包围盒遮挡、未知区块与负坐标、首包取消 24 格截断、高空射线裁剪与完整遍历一致，以及串行队列顺序、异步执行、有界容量、维护优先和关闭后清理。测试专用 Byte Buddy 升级至 1.17.8，避免旧版不支持 Java 25 的插桩错误。插件所有类目标为 Java 25（major 69）。

主线程采集眼睛、包围盒与 ChunkSnapshot，并执行 Paper/Citizens 显隐 API；工作线程完成实体包判定、区块首包分类、隐藏更新与光照处理。每连接保持网络包顺序，实体维护可在区块任务之间优先执行；最多 8192 个任务、32 MiB 保留原始包。区块入队时保留观察快照、最小 Y 与世界高度，防止传送/维度切换改变排队区块的解码布局；过时的旧世界区块直接丢弃。

隔离 Paper `1.21.11-132`（`c5eb079`）、Java `25.0.2`、PacketEvents `2.14.0` 下，最终同一 JAR 连续两轮通过完整 `privacy.cjs`。确认 44 格外可见金块和空气在首次区块包即为真实状态，无须靠近；隐藏矿物、洞穴空气、告示牌 NBT、高度图和光照受保护；墙后玩家、僵尸、掉落物及隐藏更新不发送；拆墙、三轮双向显隐、挖洞恢复和传送后完整区块重发通过。`dimensions.cjs` 另外完成连续两次主世界/下界往返，按两种世界高度解码新维度的区块，无踢出或区块解码错误。维度切换会丢弃排队的旧世界区块，维护任务不会抢先切换网络流的世界状态。

最终交付 `artifacts/SimpMC-AntiESP-1.1.1-SNAPSHOT.jar`，SHA-256 `F12E7E56B4E199BFB96FFEF3E1DA6C7BB732CDDB6660AAA1B1C8E29E78DD28E1`，与最终测试服加载文件逐字节一致。归档版本为 `1.1.1-SNAPSHOT`，40 个类均为 major 69，不包含测试类、JUnit、Mockito、Byte Buddy、Paper 或 PacketEvents 依赖。最终构建日志、两轮协议日志、跨维度日志和测试报告保存在本地 `artifacts/validation-1.21.11-1.1.1-async/`。本轮源码位于 `codex/async-1.21.11`；未推送远端或部署生产服。

本轮不复用旧版第三方组合验证结论。没有验证真实图形客户端、多人负载、生产服定制核心、ViaVersion、Folia，或当前版本与 Citizens/DecentHolograms/SkinsRestorer/BedWars 的完整组合。快照采集和显隐 API 仍有主线程成本；首包分类会消耗工作线程时间，不能保证零延迟或大型服务器性能。


## 1.1.0-SNAPSHOT：全实体过滤和首次区块保护

验证日期：2026-11-15。Java 21 下 `mvn -o verify -q` 通过，56 项单元测试通过，0 失败/错误。新增 `ChunkPrivacyTest` 覆盖首包隐藏状态与空气、真实调色板残留、隐藏 NBT、高度图、光照裁剪、最新状态优先、方块邻域优先恢复、区块卸载及换世界清理；`VisibilityTest` 新增普通生物、掉落物和有效视距检查。

隔离服务器使用 Paper `1.21.11-132`、PacketEvents `2.14.0` 和本插件 `1.1.0-SNAPSHOT`，没有加载生产插件或修改原 `test-server/` 的世界。`src/test/protocol/privacy.cjs` 使用两个真实 Minecraft 协议连接，检查原始完整区块数据和增量包：

- 初始隐藏矿物、空气格替换为石头，隐藏告示牌 NBT 和真实高度图未发送。
- 墙后玩家、普通僵尸和掉落物没有生成或位置数据泄漏。
- 隐藏方块连续变化暂缓发送；拆墙后实体重新生成，并恢复最新状态。
- 挖开相邻方块后，初始被替换的矿物和告示牌 NBT 恢复。
- 曾经可见的区域重新被墙遮挡后，不再收到该处的新变化。
- 传送离开并返回时确认收到新的完整区块包，隐藏的新状态仍被替换。

测试初期暴露了重复全区块光照射线及过量光照补发的问题，已改为预算内扫描、变更小节补发和每 tick 至多两个区块的光照恢复。另补上方块邻域优先队列，避免挖洞后等待全区块扫描才恢复洞内原有内容。先前失败轮次不算通过证据。

最终源码再次构建后，上述完整协议脚本返回 `PROTOCOL_EXIT=0`。交付文件为 `artifacts/SimpMC-AntiESP-1.1.0-SNAPSHOT.jar`，SHA-256 `907DCFECB93AD9B99179D72212B6409424505A36BC8C2060797D83BEADF9EFE2`；与本轮测试服实际加载的 JAR 哈希一致。归档内版本为 `1.1.0-SNAPSHOT`，含新增区块保护和纯发包展示实体恢复类，不含 JUnit/Mockito 或测试类。

未验证真实图形客户端观感、大型多人负载、ViaVersion/Folia、此版本与 Citizens/DecentHolograms/BedWars 的完整组合。初始占位和恢复预算可能产生短暂的地形或光照恢复延迟；没有部署生产服，也没有推送或发布远端版本。

### 复现协议测试

准备全新隔离目录 `target/privacy-server/`，放入 Paper 1.21.11 的 `paper.jar`，在其 `plugins/` 中放 PacketEvents 2.14.0 和构建产物。配置 `server-ip=127.0.0.1`、`server-port=25587`、`online-mode=false`、`view-distance=2`、`simulation-distance=2` 和平坦世界，并按服务器自己的流程处理 EULA。脚本会填方块、传送玩家和召唤实体，请只对隔离测试世界运行。

使用 Java 21，在一个终端运行 `node src/test/protocol/server.cjs target/privacy-server`。另一个终端安装 `minecraft-protocol`、`minecraft-data`、`prismarine-chunk` 和 `vec3`，令 `NODE_PATH` 指向其 `node_modules`，执行 `node --max-old-space-size=512 src/test/protocol/privacy.cjs`。命令桥仅监听本机 `127.0.0.1:25588`。测试结束后通过命令桥发送 `stop` 或在运行桥的终端按 Ctrl+C 正常停止服务器。

## 1.0.10-SNAPSHOT：隐身实体粒子过滤

验证日期：2026-11-05。Java 21 下 `mvn -B -ntp verify` 通过，49 项单元测试全部通过（0 失败/错误）。新增测试覆盖疾跑尘土脚部范围、身体周围粒子、粒子扩散范围、远处粒子、跨世界隔离，以及隐身实体位置快照和包线程隐身状态竞态。

粒子包没有来源实体 ID，因此本版本按粒子位置、扩散范围与隐身/旁观实体身体范围相交来过滤；未相交的普通粒子继续执行原有方块可见性过滤。自定义插件把粒子发在远离实体的位置，或通过其他载荷传递目标坐标，仍需专门适配。

## 1.0.9-SNAPSHOT：透明皮肤与 SkinsRestorer

验证日期：2026-10-25。Java 21 下 `mvn -B -ntp verify` 通过，47 项单元测试全部通过（0 失败/错误）。新增测试覆盖：64×64/64×32 基础层填黑、半透明像素、外层与未使用 UV 保留、细手臂、索引色 PNG 转 ARGB、非法尺寸与纹理地址拒绝、后台线程与纹理去重、64 个任务上限、256 条 LRU 上限、失败退避、关闭清理、旧任务不覆盖新皮肤，以及信息包其他字段/共享原对象不被修改。

对真实 MineSkin v2 发起请求：全透明测试 PNG 经填黑后上传，得到非空签名（684 字符）；重新下载返回的 Mojang 纹理并逐基础层检查，不再存在透明像素。此项验证的是独立 MineSkin 网络/签名链路；并非所有模型、披风、密钥和限流配置都已实测。

隔离测试服使用 Paper `1.21.11-132`、PacketEvents `2.14.0` 与真实 SkinsRestorer `15.12.6` 成品。适配器成功找到公开 API 并订阅事件。测试专用探针向有界缓存预填已生成的有效签名纹理，验证真实 `SkinApplyEvent` 的缓存替换、不更改已取消事件、关闭开关后不替换。随后调用真实 SkinsRestorer `SkinApplier#applySkin`，两个协议客户端确认自身与观察者收到替换后的 value/signature；重复换肤与 `/antiesp reload` 通过，无踢出或包解码错误。缓存命中协议用例没有执行 SkinsRestorer 内部的 MineSkin 签名请求；不能据此宣称其所有外部服务配置已端到端验证。探针与缓存预填逻辑不在成品内。

安装 SkinsRestorer 时，另一次恢复回归的测试账号在登录阶段超时，尚未进入恢复断言，原因未进一步归因。移除本次加入测试服的 SkinsRestorer 和专用皮肤探针后，最终 JAR 正常启动，原 `recovery.cjs` 的 5 轮恢复测试全部通过：检查间隔 20 时，露出后均在两服务器 tick 内恢复。未完成完整正版客户端画面、代理模式、基岩版、自定义高分辨率皮肤和多人压力测试。

配置自动迁移至版本 6，新增开关默认启用，原有选项保留。首次检查/修复需要外部网络，失败仍保留原皮肤，可能暂时或持续透明；不保证零延迟或强制禁止透明皮肤。更换完整签名纹理可能不保留原披风。

交付文件：`artifacts/SimpMC-AntiESP-1.0.9-SNAPSHOT.jar`，SHA-256 `DFF52DCE867568C161766F8AD3166285E04A958D0FA6AF5FC0A3CA1ECE25CDBC`。已检查成品包含皮肤处理类与 SkinsRestorer 软依赖声明，不含测试、探针或 SkinsRestorer/Gson 依赖副本。只操作本地隔离测试服，未部署生产服。

## 1.0.8-SNAPSHOT：保留 Tab 玩家信息包

移除 PacketEvents 对 `PLAYER_INFO_UPDATE` 的过滤，源码编译通过。Tab 信息包不再由 AntiESP 单独过滤；Paper `hideEntity` 仍用于实体可见性控制，玩家实体被隐藏时可能连带影响观察者的 Tab 显示。

本机构建环境为 Java 25.0.2。`mvn test` 完成编译后运行 36 项测试，其中 32 项通过，4 项因当前 Byte Buddy 1.15.11 不支持 Java 25 而在 Mockito mock 阶段报错；这些错误不是断言失败。`mvn -B -ntp -DskipTests package` 成功。

交付文件：`artifacts/SimpMC-AntiESP-1.0.8-SNAPSHOT.jar`，SHA-256 `5437545AFCE31F255FD2AB94E9E39B5989D78EE8DA12C35095864FC2BFB56DC3`。已核对 JAR 内 `plugin.yml` 版本为 `1.0.8-SNAPSHOT`，Paper API 版本、PacketEvents 必需依赖及 Citizens、DecentHolograms、ajLeaderboards、SimpMC-BedWars 软依赖声明正确。

## 1.0.7：DecentHolograms 与 BedWars 资源点

验证日期：2026-10-11。Java 21 下 `mvn -o -B -ntp clean verify` 通过，36 项单元测试通过。`EntityIndexTest` 覆盖可见名称、头盔物品、空白 marker 和非 marker 隐形盔甲架；`ViewerStateTest` 覆盖本人同坐标短窗口内连续反馈。

隔离测试服为 Paper `1.21.11-132`、PacketEvents `2.14.0`、Citizens `2.0.41`、DecentHolograms `2.10.1` 和本插件 `1.0.7-SNAPSHOT`。真实协议客户端以旁观模式连接，`hologram.cjs` 验证：DecentHolograms 创建的纯发包 ArmorStand 榜单文字可见；BedWars 风格真实 marker 的文字与头盔方块可见；先生成空白隐形 marker、再添加名称或头盔后可以恢复显示；空白 marker 未泄漏。测试服未安装完整 SimpMC-BedWars 或 ajLeaderboards 成品 JAR，因此这部分是按源码行为构造的协议验证，尚不是完整插件组合的画面测试。源码另发现 BedWars `HoloGram.updateForPlayer` 仅隐藏语言不匹配的文字，不重新显示语言匹配但曾被 BedWars 隐藏的文字；这属于 BedWars 自身可见性状态，AntiESP 不能代替它撤销。

`smoke.cjs` 完整通过：墙后玩家和方块/效果数据过滤、露出恢复、无 AntiXray、跨世界与区块重载、隐身/旁观切换、隐形盔甲架隐藏。测试开始时明确清除测试玩家上次运行遗留的隐身效果，避免同名离线账号跨运行保留状态。优化后的 `placement.cjs` 本轮本人放置到方块更新 10 次本机样本为 `54.1, 2.1, 14.2, 3.9, 1.9, 3.4, 3.9, 4.6, 4.6, 2.6 ms`，平均 `9.5 ms`；首包包含冷启动开销，不能代表稳定延迟。隔墙观察者未在 400ms 窗口收到所放方块，拆墙后收到最新状态。没有模拟 150ms 网络延迟，也未做完整 BedWars 对局、真实客户端观感或多人压测。

交付文件：`artifacts/SimpMC-AntiESP-1.0.7-SNAPSHOT.jar`，SHA-256 `5BEDF21C7F091EEBA930083FE1537B0CAB9AF22989DAAFC09A5F975C2B6542FE`。最终重建 JAR 与实服所加载 JAR 的全部归档条目内容逐项一致（仅容器时间戳导致文件级哈希不同）。已检查成品 `plugin.yml` 内嵌版本、PacketEvents 必需依赖及四项软依赖，含 DecentHolograms 适配类，不含测试/探针类及依赖副本。测试服已正常停止，未部署生产服。

## 1.0.6：悬浮字兼容

验证日期：2026-10-11。`mvn -o -B -ntp clean verify` 通过，35 项单元测试全部通过。当时新增了未知 `TextDisplay`、`ItemDisplay`、`BlockDisplay` 生成包放行，未知玩家、生物和 ArmorStand 仍阻止。**更正：当时把 BedWars 资源点悬浮字误认为 Display 实体；现已核对源码，其文字和浮动物品使用真实 ArmorStand，1.0.6 不能保证观战者看到资源点标识。该问题在 1.0.7 修复。**

当时新增 `EntityPolicyTest` 覆盖三种 Display 类型与 ArmorStand、玩家、生物的边界。未部署 ajLeaderboards + DecentHolograms 的真实纯发包文字，故该组合当时没有端到端验证；1.0.7 已补上 DecentHolograms 2.10.1 的实服协议验证。

交付文件：`artifacts/SimpMC-AntiESP-1.0.6-SNAPSHOT.jar`。SHA-256：

```text
FA401BF84ABA323AF86477A37D7646790ED497A40BFAA2FFF5D84369DAF2A9BA
```

已核对成品 `plugin.yml` 的版本、软依赖和测试类未打包；测试服已停止，未部署生产服。

## 1.0.5：放置反馈与积压方块处理

验证日期：2026-10-10。隔离环境：Paper `1.21.11-132`、Java `21.0.7`、PacketEvents `2.14.0`、Citizens `2.0.41 build 4138`。使用真实 Paper 服务端与 `minecraft-protocol` 协议客户端；没有部署生产服，也没有模拟真实玩家 150ms 延迟、客户端预测画面或大型多人负载。

`mvn -o -B -ntp clean verify`（Java 21）通过，34 项单元测试全部通过。新增合法交互坐标一次性/过期/限量/跨世界清理、隐藏积压只在眼睛或环境变化时重检、即时发送删除同坐标旧排队状态的测试。最初使用系统默认 Java 25 执行时，旧版测试依赖 Byte Buddy 不支持 Java 25，3 项 Mockito 测试出错；切换项目目标 Java 21 后全部通过，这不是插件运行时故障。

最终 JAR 的实服协议验证：

- `placement.cjs` 使用真实玩家放置包；开发调试时由 Paper 探针确认会触发合法放置事件。最终版放置者收到自己的方块更新，隔墙观察者在 400ms 检查窗口内没有收到更新，拆墙后收到最新状态。`/antiesp status` 显示该轮 10 次均为即时放行。旧版一次 10 次本机测量平均约 38.7ms；最终版热身后一次 10 次平均约 2.1ms。冷启动首样本曾超过 100ms；这些是协议客户端从发包到收包的单机样本，不是受控性能基准或真实客户端手感保证。
- `smoke.cjs` 完整通过：墙后玩家和方块/声音/粒子不泄漏，露出恢复，初始区块无 AntiXray，方块实体 NBT、跨世界、区块重载、隐身、旁观和高空可见目标保持原有行为。开发中曾发现积压先处理使可见瞬时声音过期；最终改为给瞬时效果预留预算后重跑通过。
- `recovery.cjs --backlog`：QueueViewer 连续 5 轮积压 8192 / 8246 个坐标；完整实体扫描间隔临时设为 20 tick，墙移除后实体均在两 tick 测试标记之前恢复，墙未移除时不提前显示。测试结束恢复间隔为 1。第二轮重复测试同样通过。
- `view-distance.cjs` 全部 7 项通过；`citizens.cjs` 普通和 packet NPC 共 10 项通过。
- 旧配置自动升级到版本 5，增加 `blocks.max-work-micros-per-player: 1500`，原有显式配置保留。最终 JAR 包内名称、版本、作者、PacketEvents 前置与 Citizens 可选依赖已核对；不含测试探针或 Mockito。

最终积压场景的最近 200 tick：实体阶段平均 224.1 μs / P95 710.9 μs / 最大 2975.1 μs；方块/效果阶段平均 1223.4 μs / P95 1982.8 μs / 最大 22940.6 μs，预算触顶 6 次。调试中的一次积压运行还出现过 227ms 极端样本，无法确认是 GC、JIT、单次调用还是其他环境因素；预算只限制每次循环继续启动新检查，不是硬实时上限。多人总耗时、真实客户端画面与生产环境 TPS 仍需观察。

交付文件：`artifacts/SimpMC-AntiESP-1.0.5-SNAPSHOT.jar`。SHA-256：

```text
229E38E8D2D2DD692E5803F36F479AA1FB425506F15EA4F6A1C7100B23CC086E
```

构建文件、交付文件与测试服加载文件哈希一致。实服日志保存为 `artifacts/paper-regression-1.0.5.log`；测试服已正常停止。

## 1.0.4：实体阶段优先、跳过无效计算与区块头读取

验证日期：2026-10-07；Paper `1.21.11-132`、Java `21.0.7`、PacketEvents `2.14.0`、Citizens `2.0.41 build 4138`，本机隔离测试服。

`mvn -o -B -ntp clean verify` 通过，30 项测试全部通过。新增测试覆盖所有强制隐藏/旁观/绕过/遮挡开关组合的规则等价性；区块头正负坐标、非零读取位置、异常后读取位置恢复、包内容不变、上游 wrapper 保留；统计窗口覆盖与 P95；实体刷新仍捕获隐身与 NPC 实体编号变化且不读取已移除的几何字段。Mockito 仅用于测试，不打入成品。

最终 JAR 的实服验证通过：

- `smoke.cjs` 完整通过：初始矿石与方块实体数据不变，墙后玩家和更新过滤，露出恢复，跨世界、区块重载、reload、隐身/旁观以及高空目标。
- `recovery.cjs --backlog`：3 个协议客户端，先加入的 QueueViewer 实测积压分别为 8192、8246、8246、8246、8246 个坐标；完整实体扫描间隔暂设 20 tick。连续 5 次在刚错过扫描后移除墙，生成包均在移除墙后、两 tick 后的服务端标记前到达，恢复后保持显示，墙未移除时不提前恢复。间隔恢复为 1。
- `view-distance.cjs` 全部通过，客户端/服务器每玩家/发送视距缩小和恢复、有效范围内目标保持显示。
- `citizens.cjs` 普通与 packet NPC 的 10 项检查全部通过；测试 NPC 关闭自动皮肤更新，下方换肤限制仍有效。
- `/antiesp status` 实际输出总计、实体、方块/效果阶段平均/P95/最大值，以及恢复调用耗时。统计单位为 μs，最多 200 个样本。

积压场景结束时的最近 200 tick 记录：总计平均 1478.4 μs、P95 2263.6 μs、最大 31136.0 μs；实体阶段平均 230.8 μs、P95 668.8 μs、最大 2212.3 μs；方块/效果阶段平均 1247.6 μs、P95 1803.9 μs、最大 30942.3 μs。这是一次小规模本机运行的数据，没有旧版同负载对照，不能据此宣称性能提升比例或大型服务器容量。

两 tick 是上述场景的恢复验证，不是所有负载下的保证，也未模拟 150ms 网络或真实客户端画面。恢复统计从确认允许到恢复调用返回，不含检测前等待、网络或客户端渲染。方块队列本身的轮询、恢复单包方式本轮未重构，大量方块积压仍可能拖慢整体 tick。未重新验证无 Citizens 启动组合，未进行异步换肤或大型服务器压力测试。

成品 `artifacts/SimpMC-AntiESP-1.0.4-SNAPSHOT.jar`，SHA-256：

```text
469A5AF258F0AFFF9749ACF460B24FEFFE5268F450FA3FB85226C67425594276
```

交付、构建与测试服加载文件哈希一致。成品元数据为作者 SimpMC、Paper API 1.21.11、PacketEvents 前置、Citizens 可选依赖；配置保持版本 4。日志保存在 `artifacts/paper-regression-1.0.4.log`。测试服已正常停止，未部署生产环境。

## 1.0.3：可见后及时恢复，不做提前显示

验证日期：2026-10-07；环境同下方 1.0.2 记录。`mvn -o -B -ntp clean verify` 通过，23 项单元测试全部通过。新增薄头顶露出、真实身体仍被墙角遮挡不得因扩张包围盒而显示的测试。

最终成品在 Paper 1.21.11 上通过：

- 完整 `smoke.cjs` 协议回归，涵盖进服、墙后移动过滤、真实露出恢复、跨世界、区块重载、隐身/旁观与恢复、非玩家隐身保护、方块更新及无 AntiXray。
- `recovery.cjs`：将完整扫描间隔暂设为 20 tick，特意在上次扫描后第 1 tick 移除墙，连续 5 次确认生成包在实际移除后、两 tick 后的服务端标记前到达；墙未移除时不恢复，恢复后在跳过完整扫描的 tick 仍保持显示。测试结束恢复间隔 1，不修改磁盘配置。
- `view-distance.cjs`：客户端、每玩家及发送视距变化时移除/恢复，范围内目标保持显示。
- `citizens.cjs`：普通与 packet NPC 的 10 项显隐、旁观及重生检查通过；测试关闭自动皮肤更新，保留下述异步换肤验证限制。
- 原版本 3 测试配置自动升级到 4，移除 `players.bounds-expansion`，原有检查间隔等其他配置保留。

两 tick 是本次场景的服务端恢复时序验证，不是所有负载下的时限保证。测试使用本机协议客户端，未模拟 150ms 网络与真实客户端渲染；未复测不安装 Citizens 的启动组合（上版记录保留）。有限采样仍可能漏掉特殊细缝；客户端插值、第三人称、其他插件隐藏和服务器跟踪范围也影响画面，不能承诺绝对零误隐藏。

成品 `artifacts/SimpMC-AntiESP-1.0.3-SNAPSHOT.jar` 与实测插件文件一致，SHA-256：

```text
D7F7B8A119554313A1C8572E4444855B2553246E0E3003AD21B464B921BAD328
```

已检查包内插件名称、作者 SimpMC、版本、前置及版本 4 配置；不含测试探针。实服日志为 `artifacts/paper-regression-1.0.3.log`，隔离测试服正常停止，未部署生产服。

## 1.0.2 历史验证

验证日期：2026-10-07（Asia/Shanghai），版本 `1.0.2-SNAPSHOT`。

环境：Paper `1.21.11-132`（`c5eb079`）、Java `21.0.7`、PacketEvents `2.14.0`。协议客户端使用 `minecraft-protocol 1.68.0` 和 Minecraft 数据 `1.21.11`，测试服仅监听本机 `127.0.0.1`。

## 单元测试

`mvn -o -B -ntp clean verify` 通过，21 项测试全部通过：8 项射线/更新队列测试、4 项强制实体策略测试、5 项可见性测试和 4 项有效视距测试。可见性测试覆盖超过旧 128 格半径的可见/被遮挡目标、潜行/游泳尺寸、近距离完整遮挡和部分露出；视距测试覆盖取最小值、未上报值、水平边界、对角线及设置变化。

## Paper 实服协议测试

`tools/protocol-test/smoke.cjs` 在启用 Citizens 的服务器上全部通过：

1. 初始区块矿石状态和告示牌 NBT 保持原值，确认不包含 AntiXray。
2. 墙后玩家不发送生成、移动、传送、元数据等更新，移除墙后重新生成。
3. 墙后单方块变化合并暂缓，暴露后恢复最新状态，告示牌 NBT 同步恢复。
4. 墙后声音和粒子不发送，正常可见效果仍发送，旁观者附近无关效果不再被范围规则误杀。
5. 定位栏过滤、区块卸载/重载、换世界和 reload 后状态清理正常，OP 不自动绕过。
6. 玩家隐身后移除、移动不泄漏，解除隐身恢复；旁观切换与恢复正常。
7. 新观察者登录第一批数据不含旁观目标实体或玩家信息条目。
8. 初始隐形盔甲架不生成；显形、再次隐形和移动过滤正常。
9. 同一水平位置、高度差超过 128 格的目标正常显示，可见远处方块更新正常发送。

高空断言以模式恢复完成后的客户端最终实体状态为准；合法的销毁/重新生成序列不作为永久误隐藏判定。

随后从隔离测试服临时移出 Citizens 和探针，仅保留 PacketEvents 与本插件，用相同成品重跑上述完整协议测试，也全部通过。停服后已恢复测试插件文件。

`tools/protocol-test/view-distance.cjs` 全部通过：

- 客户端上报视距缩小/恢复，目标移除/恢复。
- Paper 每玩家视距缩小/恢复，目标移除/恢复。
- Paper 发送视距缩小/恢复，目标移除/恢复。
- 有效 32 格水平范围内的 30 格目标保持显示。

## Citizens

使用官方构建 `Citizens 2.0.41-SNAPSHOT build 4138`，测试工具为 `tools/protocol-test/citizens.cjs` 和隔离测试服的 `AntiEspProbe`。普通 NPC 与 packet NPC 各 5 项检查全部通过：稳定显示、隐身移除、解除隐身恢复、旁观切换与恢复，以及同一 UUID 重生为新实体 ID 后保持显示。探针仅用于测试，不打包进成品。

自动皮肤抓取开启时，一次普通 NPC 解除隐身断言超时，随后重试通过。Citizens 异步皮肤更新能够重生 NPC、改变实体 ID，原断言仅等待旧 ID；没有足够证据把该次超时归因于插件或测试。最终确定性测试关闭了测试 NPC 的自动皮肤抓取和更新，10 项全部通过；这不代表已验证真实异步皮肤更新流程。

源码参考为 Citizens2 `bcde79f77331fea49362f8a18ec124b3575c7ea0` 和 CitizensAPI `22c90508d1c3d2735718bd2f9d9405a472d73ac8`。当前主分支对应新版 Minecraft，因此运行验证使用含 1.21.11 实现的 2.0.41 构建。适配通过主线程 API 快照和 Citizens 自身 packet tracker 完成，包线程不读取 Bukkit/Citizens 活对象。

## 范围与限制

普通玩家水平边界为 `min(Paper 每玩家视距, 发送视距, 客户端上报视距) × 16`。高度差不缩短边界，服务端自身实体跟踪范围、垂直跟踪设置和区块发送状态仍生效。客户端实体距离滑块未单独上报，不能读取。

这是原版 1.21.11 协议的定向验证，不是所有外挂或零误隐藏证明。未覆盖全部 Citizens 伪装/皮肤/子插件、其他 Citizens 版本、非 Citizens 纯发包实体、ViaVersion、Folia、大型服务器负载、全部细缝与客户端动画/第三人称相机。隐形盔甲架全息文字仍按强制规则隐藏。粒子包无来源 ID，当前按位置和扩散范围与强制隐藏实体身体范围相交过滤；自定义插件把粒子发在远离实体的位置或将目标放入其他载荷时仍未覆盖。

测试使用临时离线客户端和平坦世界，不应对生产世界运行。

## 成品与记录

成品：`artifacts/SimpMC-AntiESP-1.0.2-SNAPSHOT.jar`。SHA-256：

```text
B10DB047368647062ACE4C1F46503050EB9A9291010158530FBD25C0545C0C93
```

构建输出、实际测试服加载的文件与交付文件哈希一致。已检查包内 `plugin.yml` 的名称、作者、版本、Paper API 和前置声明，以及版本 3 的默认配置；不包含测试探针或 Paper、PacketEvents、Citizens 依赖类。

实服日志保存在 `artifacts/paper-smoke-1.0.2.log`、`artifacts/citizens-final-1.0.2.log` 和 `artifacts/without-citizens-1.0.2.log`。隔离测试服已正常停止，未部署到生产服务器。
