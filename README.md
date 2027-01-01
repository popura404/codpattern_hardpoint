# COD Pattern 热点战

热点战 **0.2.0** 适用于 Minecraft 1.20.1、Forge 47.4.0 和 Java 17。客户端和专服均需安装同一版热点战、COD Pattern **1.0.1 或更高版本**及其要求的 TaCZ。最低版本范围为 `[1.0.1,)`。部署还需要主协议 26、`codpattern:deployment_v2` 协议 2、握手次版本 2 和匹配的模式描述符。

准备结束后自动开启 CDP 小地图，比分栏居中置顶，小地图与比分栏重叠时比分栏下移。小地图按占领状态为当前热点编号着色，开场 5 秒和每轮最后 10 秒以淡紫色预告下一热点。结算或离房时撤销显示。队友和雷达标记由可选的连杀附属提供。

## 在三维工作台部署地图

1. 权限等级 2 的管理员按主模组的地图部署键，或使用主手、副手中的通用部署仪 `codpattern:map_deployment_tool`。按键入口无需持物。使用物品打开后请保持原手、原物品栈。
2. 选择「热点战」模式（`hardpoint`，别名 `hp`）。新建时填写地图名并选择本维度的两个对角，范围需有长度、宽度和高度。已有地图可直接选择并调整范围。开局前应确保出生点所在区块已加载且地面安全。
3. 选择图层和分区，在视口放置、移动或删除点位。可编辑出生朝向、移动热点的两个角、修改名称、前移或后移热点。地图按 P1、P2、P3 的顺序循环。清空前务必核对当前分区和数量。

| 图层 | 开局数量 | 规则 |
| --- | --- | --- |
| 初始点 | 红、蓝各 1 至 64 | 点击安全地面上表面。两队初始点之间不得重位。清空只作用于选中队伍。 |
| 共享动态点 | 1 至 128 | 双方共用复活池。池内不得重复，可与初始点同位。 |
| 热点区域 | 2 至 64 | 名称去除首尾空白后须有 1 至 32 个字符，忽略大小写判重，不得含控制字符。两角可重合。同高时占领区向上增加一格，高度不同时包含两角之间的全部楼层。整个占领区必须在地图内。 |

地图最多有 320 个元素。可以保存尚未布置完整的草稿。工作台提供预览、撤销和重做，保存后以服务端回执及重新读取的顺序为准。编辑取点与地图摘要不会加载远端区块。玩家可以从大厅发起开局投票，服务端会读取出生点地形，检查支撑、净空、积水和危险方块。房间有人、对局进行中或恢复未完成时请先解决占用原因。修订冲突时先重新读取、核对差异再提交。操作结果未知时查询原回执，勿新建操作重复发布。

使用主模组的地图管理键或 `codpattern:map_management_tool` 维护结束传送点、改名、归档删除或强制结束。部署与管理权限分离。部署草稿不会改动管理端设置的结束传送点。

管理端移动结束点会保留点的扩展字段。清除并保存后再新增的点不会继承旧点的扩展字段。如果运行期间有人直接改动地图文件，刷新详情后仍可能收到修订冲突。请先备份并核对磁盘文件与当前房间数据，在隔离副本中重启确认应保留的版本。

## 0.2.0 变更与升级

- 0.2.0 只注册一个模式和一个统一部署提供者。已移除原 `codpattern_hardpoint:deployment_tool`、独立面板、持物预览和旧部署通道，旧动作编号 0、1 均停用。旧物品不会转换为新工具。升级前请检查背包、箱子和掉落物，缺失物品可能被清空。残留 NBT 和旧草稿不会授予权限。
- 本次提供者的描述符指纹有变。先停止编辑并核实旧版本回执。在原世界身份和路径下用旧配套版本完成未决事务并重启复核。不要删除 `.pending`、改写指纹或用历史 `.result` 代替恢复。停服备份原模组、配置、完整世界及附属文件，在隔离副本中同步升级客户端和服务器。核对三层数据、结束点和一局对战后再切换。
- 继续使用世界目录 `serverconfig/codpattern/maps/hardpoint/m-<地图名的 UTF-8 十六进制>/map.json`，原生 `schemaVersion` 仍为 1。旧图缺少 `dynamicSpawns` 时按原有红队、蓝队初始点顺序生成共享点。首次编辑初始点时会固定编辑前的共享副本，显式的 `[]` 始终表示空池。读取或自动保存不会重写原文件。已编辑元素通过 `cdpHardpointId` 保留身份，未知属性随元素移动和重排。
- 卸载时保留完整地图目录和事务日志，勿让其他模式占用。装回同版后重新检查地图与回执。回滚前停止写入并保留故障现场和新增编辑。用同一备份时间点的旧配套模组、世界和配置恢复，逐个核对升级后变更。勿仅替换旧 JAR。

## 对局规则

玩家从 CDP 大厅加入「热点战」，选择阵营并准备。每队最多 6 人，两队都有人且全部准备后，可以发起开始投票。全员同意后，房间界面关闭，玩家在原地倒计时 **10 秒**。最后 3 秒画面逐渐变黑，随后双方传送到各自出生点，领取所选 CDP 背包。接下来的 **20 秒**为准备阶段，移动、开火与投掷均锁定。准备结束即可行动，比赛时钟启动。再过 **5 秒**，首个热点开放。

| 活动热点内的队员 | 团队得分 | 比赛总倒计时 |
| --- | --- | --- |
| 只有红队或只有蓝队 | 独占方每秒得 1 分，人数不会加速 | 暂停 |
| 双方都有人 | 双方停分 | 暂停 |
| 无人 | 双方停分 | 继续 |

热点轮换参考《使命召唤：黑色行动 6》。每个热点持续 **60 秒**，最后 **10 秒**预告下一个热点。热点自身的时钟在独占、争夺和空置时都会继续。只有本房间内存活的队员可以占点。个人占点时长按每名参与独占的队员分别累计。[官方热点模式指南](https://www.callofduty.com/guides/blackops6/modes/call-of-duty-guides-black-ops-6-multiplayer-mode-guide-hardpoint)

先到 **250 分**的一队获胜。5 分钟比赛总倒计时耗尽时，分高者获胜，同分平局。投票通过后若一队全部离房，留场队获胜。开局用己方初始点。阵亡队员在 3 秒后从共用动态点复活。系统先过滤地面不安全或被堵住的点，优先选择避开近处敌人视线及当前热点内部的位置，再结合敌我距离、近期己方阵亡位置和热点距离评分。若所有候选都处于敌方压力下，从地形安全的点中择优。如果暂时没有地形安全的落点，每秒重试一次。重生时领取 CDP 当前选中的背包。

对局信息居中置顶，显示比分、比赛时间、当前热点及轮换预告。血条、投掷物和击杀信息沿用内置模式的界面。安装 `cdp-Killstreak` 1.6.1 或以上版本时，可以按背包里的设置获取并呼叫连杀奖励。

结算使用内置模式的胜负动画和双栏战绩表，显示最终比分、击杀、死亡、K/D 和最高连杀。结算结束后可在同一房间重新准备。

## 构建与验证

使用本仓 Gradle Wrapper 和 Java 17。将完整主包及同版的 `codpattern.json`、`codpattern.properties` 放在独立目录，使用同版的 `addon-host.gradle` 和 `deployment-abi.gradle` 检查清单、版本、协议、公开签名、内嵌依赖和双摘要。下例从环境变量 `CDP_BUNDLE` 读取带 `testkit` 的冻结包目录。若使用主仓源码中的脚本，可将 `$init` 指向相同修订的 `tools/addon-host.gradle`。离线缓存已准备好时可加 `--offline`。

```powershell
$bundle = (Resolve-Path $env:CDP_BUNDLE).Path
$init = (Resolve-Path (Join-Path $bundle 'testkit/addon-host.gradle')).Path
$candidate = Join-Path $bundle 'codpattern-1.0.1.jar'
$hostArgs = @('-I', $init, "-PcdpBundle=$bundle", "-PcodpatternJar=$candidate",
    '--console=plain', '--no-daemon', '--max-workers=1', '--no-parallel')
function New-HardpointTestWorld([int]$Port) {
    $dir = 'build/deployment-qa/' + [Guid]::NewGuid().ToString('N')
    New-Item -ItemType Directory -Path "$dir/config" -ErrorAction Stop | Out-Null
    Set-Content -LiteralPath "$dir/config/fml.toml" -Encoding ascii -Value 'versionCheck = false'
    Set-Content -LiteralPath "$dir/server.properties" -Encoding ascii -Value @(
        'server-ip=127.0.0.1', "server-port=$Port", 'enable-query=false', 'enable-rcon=false')
    return $dir
}
.\gradlew.bat @hostArgs checkHardpointRules checkHardpointMinimap checkHardpointDefinition build checkHardpointPackage
if ($LASTEXITCODE -ne 0) { throw 'Hardpoint build failed' }
$run = New-HardpointTestWorld 38820
.\gradlew.bat @hostArgs runGameTestServer "-PgameTestRunDir=$run"
```

`gradle.properties` 记录主包基线提交、版本和 SHA-256、SHA-512。构建使用摘要区分映射缓存。仅使用 `-PcodpatternJar` 时仍会校验锁定值，缺包或摘要不符时中止。输出为 `build/libs/codpattern-hardpoint-0.2.0.jar`。包内不含主模组、旧工具、GameTest 类或测试结构。原版主包对照须使用历史检出。

规则、小地图和定义检查覆盖计分与轮换、显示边界、旧档、身份与未知字段、容量上限和批量保护。Forge GameTest 使用隔离世界和模拟连接的服务端玩家，经过主模组 OPEN、协商、取点、写入队列与回执，覆盖并发、权限、管理和实际对局逻辑。此测试不覆盖真实客户端渲染或 TCP 连接。

重启读回使用新目录。先执行编辑阶段，成功后对同一个测试副本连续执行两次恢复。测试会复用原管理员身份和操作号，核对持久回执与地图文件的逐字节一致性。恢复阶段会确认初始点和共享动态点所在的两个远端区块在摘要与编辑检查后仍未加载，再从大厅投票进入远端地图并结束对局。请勿指向正常游戏目录。示例的两个回环端口若已占用，请换成空闲端口。

```powershell
$restart = New-HardpointTestWorld 38821
foreach ($stage in 'edit', 'resume', 'resume') {
    .\gradlew.bat @hostArgs runGameTestServer "-PgameTestRunDir=$restart" "-PhardpointTestStage=$stage"
    if ($LASTEXITCODE -ne 0) { throw "Hardpoint $stage failed" }
}
```

五组测试均通过后，日志应显示 `All 5 required tests passed`。管理测试模拟外部新增、删除或移动结束点，逐一核对改名、设置和清除均会被拒绝。移动、清除和重新设置结束点后分别执行批量保存，核对文件字节与内存基线。保存失败时也会检查原定义。默认测试和编辑阶段还会模拟一次 `hp-old-omitted` 批量写入冲突，随后应有 `PASS Hardpoint expected bulk conflict`，确认原文件未被覆盖。恢复阶段不会注入该批量故障。

`runClient` 和 `runServer` 使用各自的 `-PdeploymentRunDir=<隔离目录>`。禁止复用正常游戏目录。
