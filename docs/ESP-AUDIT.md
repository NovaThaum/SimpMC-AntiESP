# ESP 检查记录（更新至 2026-10-11 / 1.0.7）

> 以下为 1.0.x 历史审计。1.1.0 已改为全实体遮挡过滤，并加入首次区块、隐藏空气、调色板、方块实体 NBT、高度图和光照保护；旧文中“初始区块原样发送”和“普通生物不隐藏”的结论不再适用。当前行为见 README，当前验证见 VALIDATION.md。

目标为 Paper 1.21.11 的服务端数据最小化。客户端是否显示透视框、射线或雷达只是表现形式；关键是有没有收到可定位的数据。不声称覆盖所有外挂或所有插件侧信道。

## 已检查的客户端实现

以下是本次通过上游公开源码确认的行为，链接指向可变化的 master 分支：

- Meteor [ESP](https://github.com/MeteorDevelopment/meteor-client/blob/master/src/main/java/meteordevelopment/meteorclient/systems/modules/render/ESP.java) 遍历客户端可渲染实体；[Tracers](https://github.com/MeteorDevelopment/meteor-client/blob/master/src/main/java/meteordevelopment/meteorclient/systems/modules/render/Tracers.java) 有显示隐形实体的选项。
- Meteor [Nametags](https://github.com/MeteorDevelopment/meteor-client/blob/master/src/main/java/meteordevelopment/meteorclient/systems/modules/render/Nametags.java) 根据客户端实体信息显示名字和额外状态。
- Meteor [StorageESP](https://github.com/MeteorDevelopment/meteor-client/blob/master/src/main/java/meteordevelopment/meteorclient/systems/modules/render/StorageESP.java) 遍历客户端方块实体，箱子位置可以来自初始区块。
- Wurst [PlayerESP](https://github.com/Wurst-Imperium/Wurst7/blob/master/src/main/java/net/wurstclient/hacks/PlayerEspHack.java) 使用客户端玩家实体，并可不过滤隐身玩家。

所以，仅设置原版隐身标志无法阻止 ESP。必须使其他观察者不获得对应实体，并拦截后续同步。

## 当前覆盖与剩余途径

| 功能或信息源 | 当前处理 | 限制/仍能利用的信息 |
| --- | --- | --- |
| PlayerESP / Tracers / Nametags / 玩家雷达 | 墙后普通玩家隐藏；旁观和隐身玩家强制隐藏；恢复可见后重新跟踪 | 曾经收到的位置可以永久缓存；这里没有逐一运行全部客户端模块 |
| 显示隐形生物/盔甲架 | 按实体隐形状态阻止生成与后续数据；经确认的展示型盔甲架例外 | 展示条件相似的其他插件隐形盔甲架也可能被识别为全息图；未知纯发包盔甲架仍隐藏 |
| 旁观者定位 | 隐藏实体、玩家信息条目；从连接早期开始保护 | 自身旁观状态仍正常同步；不是匿名在线人数/聊天身份系统 |
| 定位栏 | 默认拦截 waypoint | 显式关闭或绕过可放行普通定位栏；强制实体保护本身不关闭 |
| 装备、属性、元数据、骑乘、拾取、伤害引用 | 隐藏实体的数据与关联 ID 过滤或改写 | 外围载具/掉落物/弹射物的真实活动仍可能提供线索 |
| SoundESP / ParticleESP | 实体声音按实体过滤；粒子按位置/扩散范围与强制隐藏实体身体范围相交过滤 | 粒子包没有来源实体 ID；自定义插件在远离目标的位置发粒子或携带额外目的地时，仍需单独适配 |
| 挖掘/容器/红石更新定位 | 隐藏方块变化与方块实体更新延迟到可见；瞬时动作不可见则丢弃；隐藏实体的挖掘动画过滤 | 初始区块仍是真实世界；不是对建筑活动的完整匿名化 |
| StorageESP / ChestESP / SpawnerESP | 不改初始区块；只过滤后续更新 | 已加载箱子、刷怪笼等位置仍可读出。完整屏蔽需要另行改变初始数据，当前按要求不做 |
| MobESP / ItemESP / 载具与弹射物 ESP | 隐形实体强制隐藏 | 普通非隐形非玩家实体尚未按遮挡隐藏，这一类仍可用 |
| Freecam | 可见性取服务器眼睛位置，客户端独自移动相机不会使服务端重新放行目标 | 已加载的真实地形仍可观察，客户端旧实体缓存也无法撤回 |
| 地图/物品追踪/其他插件消息 | 尚无通用脱敏 | 地图标记、追踪罗盘类物品数据、其他插件发送的坐标需要逐项审计 |
| Citizens NPC / ajLeaderboards / SimpMC-BedWars 悬浮字 | 普通 NPC 距离/显隐交给 Citizens；隐身/旁观 NPC 仍强制隐藏；Display 类型及 BedWars 展示型真实盔甲架保留；DecentHolograms 纯发包盔甲架按公开 API 实体 ID 确认 | 未安装或 API 不兼容的 DecentHolograms 无法识别其虚拟盔甲架；未知纯发包 NPC、ArmorStand 仍可能被拦截 |

普通玩家使用服务器每玩家视距、发送视距和客户端上报视距的最小值作为水平边界，服务器自身跟踪范围仍可更小。原固定 128 格三维半径已移除，避免开阔远处/高空目标误隐藏。

1.0.3 使用当前真实包围盒，移除扩张，不根据延迟或运动预测提前恢复。隐藏目标每 tick 复查；初次跟踪直接检查当前视线。有限采样仍不能证明覆盖任意细缝、客户端插值与第三人称视角，低延迟也不消除服务器和客户端时间差。

1.0.4 将全部观察者的实体阶段放到方块/效果阶段之前，跳过已由规则确定结果的射线，精简实体状态读取及区块头解析；防护范围与不提前恢复原则不变。耗时统计用于观察服务端执行情况，不表示客户端显示延迟。

1.0.5 修复合法放置时本人反馈排队的延迟。仅对本人已发生的合法放置/挖掘坐标一次性放行，或在主线程确认近处位置实际可见时直接发送；墙后其他观察者仍被拦截。隐藏积压改为眼睛位置或方块/区块变化时重检，不对静止世界每 tick 重复扫同一批隐藏坐标；借鉴 ESU 的触发式处理方式，但不复制其区块伪装、反矿透或初始区块改写。

1.0.6 为悬浮字兼容增加纯发包 Display 类型白名单。该版本误以为 BedWars 资源点已改为 Display 实体，因此资源点隐形盔甲架仍会在观战时被隐藏。

1.0.7 按现有 BedWars 源码识别带可见文字或头盔物品的真实隐形 marker 盔甲架，并通过 DecentHolograms 公开 API 对其纯发包盔甲架进行 ID 级确认。普通玩家、旁观/隐身玩家以及空白隐形 marker 的强制保护不变。本人合法放置的多包反馈短时间连续放行，混合多方块包仅立即发送本人坐标；墙后其他位置继续过滤。

## 后续优先级建议

1. 如果需要扩大到所有实体 ESP，增加可配置的生物/掉落物/载具/弹射物遮挡，并先处理骑乘链、钓鱼线、投射物所有者和恢复时序。当前没有默认为所有普通实体启用遮挡。
2. 对粒子内嵌目标坐标、地图图标和物品追踪组件增加协议级审计，按照实际服务器使用场景选择过滤策略。
3. 在真实玩家客户端及实际插件组合中检查转角、战斗、骑乘、传送和隐形全息文字，再进行多人压力测试。

这些是剩余覆盖面的建议，不表示已经实现或测试通过。当前成品范围是玩家遮挡、强制旁观/隐身实体保护和不可见位置的后续方块更新过滤，不包含 AntiXray。
