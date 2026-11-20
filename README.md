# SimpMC-AntiESP

当前远端分支为 **1.8**。请使用 [legacy-1.8/README.md](legacy-1.8/README.md) 中的 Java 25 构建与安装步骤，成品版本为 `1.1.2-1.8-SNAPSHOT`；首次区块发送真实地形，不再使用石头占位。Paper 1.21.11 请切换远端 `1.21.11` 分支。下文为根目录保留的 Paper 历史说明，不代表此分支 legacy 成品的当前行为。


需要 **1.8.8 + Java 25** 时，使用独立的 [legacy-1.8 构建](legacy-1.8/README.md)。它要求 `v1_8_R3` 核心，兼容范围、验证结果和限制见该目录；根目录仍构建 Paper 1.21.11 版本。

作者：**SimpMC**。平台：**Paper 1.21.11 / Java 21+**，前置：**PacketEvents 2.14.0**。当前版本 `1.1.0-SNAPSHOT`。

## 防护行为

- **登录即自动保护**，无需执行命令。连接在 Bukkit 进服事件之前建立保护状态，尚未完成可见性判断的实体生成包不会直接放行。
- **旁观玩家、隐身玩家和普通隐形实体始终对其他观察者隐藏**；自身必要的同步保留。仅对明确识别为展示用途的全息实体作例外，不豁免玩家。OP、绕过权限、排除世界、关闭普通玩家遮挡都不会豁免强制隐身/旁观规则。
- 对所有真实实体（玩家、生物、掉落物、NPC、展示实体等）使用服务端眼睛位置和当前真实包围盒多点遮挡检测，墙后隐藏、露出恢复。全方向判断，不要求位于准星方向。不扩大包围盒，不按延迟或速度预测提前恢复。所有目标每 tick 复查，初次跟踪时直接检查当前视线；不再保留延迟隐藏或跳过可见目标检测的选项。
- 每 tick 先完成全部观察者的实体显隐，再处理方块/效果队列；强制隐藏或无需玩家遮挡的目标跳过无效射线。方块阶段重新读取当前视线，保持事件回调后的世界状态正确。
- 普通玩家的水平边界为 `min(Paper 每玩家视距, 发送视距, 客户端上报视距) × 16` 格，随视距变化更新，不用高度差缩短范围。服务器自己的实体跟踪范围、垂直跟踪设置和区块发送状态仍然生效；客户端实体距离滑块不通过协议单独上报，无法读取。
- 可选 Citizens 适配在主线程读取 NPC 状态；NPC 同样接受墙体遮挡检查。`packet` NPC 恢复时使用 Citizens 自己的跟踪器，并尊重它的玩家过滤。
- 悬浮字也接受视线检查。纯发包 `TextDisplay`、`ItemDisplay`、`BlockDisplay` 和经 DecentHolograms API 确认的盔甲架保留最新位置、元数据和装备，在可见时重新生成。纯发包展示实体按生成位置所在方块检测，真实实体按实际包围盒检测。BedWars 风格的有文字或头盔的隐形 marker 展示架仍豁免强制隐形规则，但不豁免遮挡规则；空白隐形架继续隐藏。
- 通过 Paper 实体跟踪及 PacketEvents 双层过滤，拦截目标的生成、移动、旋转、传送、装备、元数据、属性、效果、声音和动画；处理乘客、牵引、拾取、伤害来源等引用。不单独过滤 Tab 玩家信息包。
- 默认屏蔽定位栏 waypoint 包。
- 默认后台检查玩家皮肤，将身体基础层的透明/半透明像素填为不透明黑色，保留帽子、衣服、裤子外层及未使用区域的正常透明。支持 64×64、旧版 64×32 和细手臂模型；修复后使用 MineSkin 重新生成签名纹理。
- 对观察者不可见的单/多方块更新和方块实体更新暂缓发送，同一坐标合并到最新状态，暴露后恢复。区块卸载和换世界清除旧队列。主线程内近处经视线确认可见的更新可直接发送；本人最近交互的坐标也必须通过可见性检查，避免交互后的隐藏变化绕过保护。
- 借鉴 ESU 的事件驱动思路，隐藏积压在观察者眼睛位置或方块/区块变化前不反复做相同的射线检查；变化后重新扫描。方块/效果处理有每观察者每 tick 的可调目标耗时预算，瞬时效果保留处理份额。实体阶段仍先于这些工作。
- 方块动作、挖掘动画、坐标声音、粒子和世界效果经过可见性检查；瞬时效果过期丢弃，不会在数秒后补播。无来源 ID 的粒子会额外按位置与扩散范围过滤隐身/旁观实体附近的效果，覆盖疾跑尘土和身体周围粒子；带实体 ID 的声音仍按该实体过滤。
- **保护首次区块和整块重发**：隐藏区域的真实方块（包括空气）以石头占位，重新构造调色板，移除隐藏方块实体 NBT 和真实高度图，只发送已确认可见格的光照。真实快照只保留在服务端；可见后按区块小节批量恢复方块，再恢复 NBT 和光照。后续区块重发同样执行保护，不能绕过增量过滤。

区块恢复与后续更新共用每观察者每 tick 的耗时预算，实体显隐阶段先执行。初次区块改写需要遍历区块内容，首包按有效视距内的实际遮挡判断，不再以 24 格半径把更远的可见位置替换为石头。恢复优先处理方块变化周围、玩家附近及所在高度，保留全高度轮询；光照恢复每 tick 最多处理两个区块的变更小节。视距大、区块多或快速移动时，会增加 CPU、内存和同步流量，可能出现占位方块或光照延迟恢复。请用真实客户端验证观感，并按负载调整预算和快照上限。已发送过的内容可能被客户端永久记住，隐藏后停止发送新变化无法擦除它之前保存的地形。

## 安装与命令

把 `SimpMC-AntiESP-1.1.0-SNAPSHOT.jar` 与 [PacketEvents Spigot 2.14.0](https://github.com/retrooper/packetevents/releases/tag/v2.14.0) 放入 `plugins/`，重启 Paper 1.21.11，让玩家重新连接以清除旧版已经发送的区块。Citizens、DecentHolograms、ajLeaderboards、SimpMC-BedWars 和 SkinsRestorer 为软依赖；未安装时核心保护仍可用。旧版本的第三方组合测试记录保留在验证文档，不能替代此版本重新验证。

- `/antiesp status`（别名 `/sae status`）：查看隐藏关系、待同步坐标、拦截/恢复、即时放行和方块预算触顶计数；玩家执行时还显示自身服务器、发送、客户端和有效视距。另显示最近最多 200 tick 总耗时、实体阶段（含状态刷新）、方块/效果阶段的平均/P95/最大值，以及最近最多 200 次恢复调用耗时。
- 状态末行显示皮肤检查开关、后台任务与缓存占用、已检查/修复/失败计数及签名服务来源。
- `/antiesp reload`：重载配置；容量调整对新连接生效。旁观/隐身保护持续启用。
- `simpmc.antiesp.admin`：管理权限，默认 OP。
- `simpmc.antiesp.bypass`：绕过普通实体遮挡和区块保护，默认 false，OP 不自动获得。不能绕过旁观/隐身保护。

旧配置升级为版本 7，把 `players.enabled` 迁移为 `entities.enabled`（现在控制全部实体），移除 `players.check-interval-ticks` 和 `players.hide-delay-ticks`。`blocks.enabled` 同时控制首次区块与后续更新保护。新增 `blocks.terrain-checks-per-tick` 控制恢复扫描数量，`blocks.max-terrain-chunks-per-player` 限制每观察者快照数量；超过快照或更新队列容量时断开该连接，不会放行隐藏数据。`excluded-worlds` 和绕过权限仍可显式关闭对应观察者的普通防护。

## 透明皮肤与 SkinsRestorer

皮肤每秒检查一次，首次登录或换肤需要后台下载与签名时间，期间保留原皮肤，不阻塞登录、主线程或发包线程。只接受 Mojang `textures.minecraft.net` 的纹理地址；单次响应最大 64 KiB，并在解码图片前验证尺寸。

安装 **SkinsRestorer 15.x** 时，通过其公开 `SkinApplyEvent` 读取实际选择的皮肤；命中缓存直接替换事件属性，未命中则后台处理，之后通过 Paper profile API 刷新当前仍匹配的皮肤。不会写入 SkinsRestorer 的皮肤选择/数据库，不覆盖玩家随后更换的新皮肤。签名调用复用 SkinsRestorer 的 MineSkin API、密钥、限流与可见性配置。适配按 `15.12.6` 的公开 API 实现。

未安装 SkinsRestorer 时直接请求 MineSkin v2；可在 `skins.mineskin-api-key` 填写自己的密钥。修复的 PNG 会提交给 MineSkin；直连请求使用 unlisted，复用 SkinsRestorer 时请按需设置它的 `api.mineskinSecretSkins`。没有透明基础像素的皮肤不提交签名。签名纹理必须整体替换，原纹理内的披风不保证保留；本功能不处理基岩版自定义/高分辨率皮肤和本地客户端自行替换的皮肤。

只有一个后台工作线程；全服最多 64 个待处理纹理、256 个缓存条目，按纹理去重且不缓存 PNG/图片对象。成功缓存 24 小时，失败保留原皮肤并退避 5 分钟；满队列任务等待后续检查重试。缓存仅在内存中，停服清除。`skins.fill-transparent: false` 可关闭后续处理，但不会自动恢复已经替换的皮肤，可重新应用原皮肤。外部网络、额度、密钥或签名失败时仍可能保持透明皮肤，因此此功能不是无网络依赖的强制禁止透明皮肤策略。

恢复调用耗时从本插件确认允许恢复开始，到 Paper/Citizens 恢复调用返回为止；不表示客户端已收到或渲染实体，也不包含露出到下一次检测之间的等待。最近 200 tick 在 20 TPS 时约为 10 秒，服务器卡顿时不是固定 10 秒。统计只在查询时排序。

## 边界与兼容性

- 已发送的旧位置无法从外挂历史缓存中撤回。进入隐藏状态后停止新数据，不保证客户端忘记旧数据。
- 首次区块保护会替换所有不可见状态，而不仅是矿物和箱子；不会向客户端公开隐藏洞穴的空气布局。它改变客户端地形副本，不修改服务端真实方块。
- 符合展示条件的 BedWars 式真实盔甲架，以及 DecentHolograms API 确认的纯发包盔甲架保留；普通隐形盔甲架、隐身 Citizens 实体和未知虚拟盔甲架仍隐藏。Citizens 的普通和 packet NPC 有专门的状态与恢复适配。其他没有服务端实体记录的 NPC 和未知虚拟实体仍采取未知生成不放行的策略。
- BedWars 自己调用的 `Player#hideEntity(BedWars, entity)` 是独立的隐藏声明，AntiESP 无法替 BedWars 撤销。现有资源点 `HoloGram.updateForPlayer` 对语言不匹配只执行隐藏，匹配时直接返回；语言切换后可能缺少对应的 `showEntity`。若将资源点改为 `TextDisplay` + `ItemDisplay`/`BlockDisplay`，仍须在观战加入和语言变化时明确显示匹配语言、隐藏其他语言，并在生成器销毁时清理实体。真实 Display 不需要 BedWars 专用 API，也无需设置实体隐身标志。
- Paper `hideEntity` 用于实体跟踪；玩家隐藏也可能影响该观察者的 TAB 列表。不会向其他客户端保留隐身玩家的护甲、手持物或悬浮名字。
- 只将 Bukkit 标记为 occluding 的方块当作障碍；玻璃、树叶及部分形状保守透过，可能少隐藏。第三人称或 Freecam 的客户端相机位置不参与服务端视线判断。
- 默认每 tick 检查，无近距离穿墙豁免、无隐藏延迟。恢复在确认可见的检查中调用 Paper 重新跟踪；网络传输、区块就绪、其他插件隐藏及客户端处理仍影响实际显示时间。
- 近处确定可见的方块变化可即时送达；异步发送、较远或暂时无法确认可见的更新仍需排队，因此不能保证所有变化都零延迟。方块预算是目标上限：单次判断、其他插件调用、GC 停顿和多人总耗时可能超出。队列超限或协议异常会断开受影响观察者，避免放行隐藏数据或长期不同步。
- 声音过滤会抑制墙后本来能听见的声音。粒子包没有来源实体 ID，插件按粒子包位置和扩散范围与隐身/旁观实体身体范围相交来拦截；自定义插件若把粒子发在远离实体的位置，或在粒子载荷中携带额外目标坐标，仍需专门适配。地图图标、物品追踪数据、自定义插件消息尚未完整覆盖。
- 多点射线改善局部露出判断，但不保证所有细缝、客户端动画和第三人称相机都与服务端眼睛判断一致，不能承诺零误隐藏。
- 当前主线程刷新已加载实体状态，并对观察者跟踪过的所有实体进行遮挡检测，未完成大型服务器压测。ViaVersion、多版本客户端、Folia、其他版本和虚拟实体/方块插件组合不在本次实测范围。

## 构建与验证

```text
mvn -B -ntp verify
```

输出 `target/SimpMC-AntiESP-1.1.0-SNAPSHOT.jar`。Paper、PacketEvents、Citizens、DecentHolograms、ajLeaderboards、SimpMC-BedWars、SkinsRestorer 和测试依赖均不打包进本插件。

本地单元测试和 Paper 实服协议测试见 [验证记录](docs/VALIDATION.md)。测试客户端检查收到的数据包，不替代真实游戏客户端的画面体验测试和多人负载测试。

## 本地参考资料

- [ESU](https://github.com/Rothes/ESU)，参考提交 `0f6c6976065fb91f0f93e42e7f90e1b00554fcce`。
- [PlayerCulling](https://github.com/MinceraftMC/PlayerCulling)，参考提交 `70c50b0682786e8e90428d2e1ebfb9fb4ac9ee7a`。
- [PacketEvents](https://github.com/retrooper/packetevents/tree/v2.14.0)，协议类型及序列化 API。
- [Citizens2](https://github.com/CitizensDev/Citizens2/tree/bcde79f77331fea49362f8a18ec124b3575c7ea0) 与 [CitizensAPI](https://github.com/CitizensDev/CitizensAPI/tree/22c90508d1c3d2735718bd2f9d9405a472d73ac8)，已获取到本地，另用 Paper 1.21.11 对应 Citizens 构建进行实测。
- [ajLeaderboards](https://github.com/ajgeiss0702/ajLeaderboards) 与 [DecentHolograms](https://github.com/DecentSoftware-eu/DecentHolograms)，已获取源码到本地；DecentHolograms 2.10.1 在 Paper 1.21.11 实测。ajLeaderboards 提供排行榜占位符，当前服务器的悬浮字实体由 DecentHolograms 生成。

参考源码、反编译结果与原始 JAR 保留在 `upstream/`、`decompiled/`、`artifacts/original/`，不打包进插件。
