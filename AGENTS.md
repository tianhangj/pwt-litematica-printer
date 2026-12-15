# AGENTS.md

## 1. 工作规范与环境要求
- **本地配置**：额外读取 `AGENTS-local.md`，其内容等同于本文件规则执行。
- **Java 环境**：项目使用 **Java 25**。优先采用 `AGENTS-local.md` 记录的本地 JDK；若无记录则探测 `PATH` 中的 `java`，仍找不到或版本不符时须先询问用户并获同意后再写入 `AGENTS-local.md`。
- **环境变量约束**：JDK 仅通过 `JAVA_HOME` 环境变量引入，**严禁将任何本地绝对路径写入项目文件**。
- **文档与进度**：重要开发进度、关键变更与验证结果须及时记录到 `PROGRESS.md`，技术设计修改或增加时更新 `tech.md`。
- **受保护文件**：修改 `AGENTS.md` 或 `AGENTS-local.md` 前，必须取得用户的明确同意。

## 2. 项目概览
**PWT Litematica Printer** 是一个基于 Fabric 的 Litematica 配套服务端投影打印机模组（协议 `LGPL-3.0`，Java 25 + Mojang 官方映射）。

- **版本架构**：服务端固定 **Minecraft `26.1.2`**；客户端跨版本支持 **`26.1.2` / `26.2` / `26.3`**（通过 ViaVersion 互通；`26.1.2` 客户端内嵌服务端模块以支持单人模式）。
- **核心定位**：强依赖伴生服务端执行权威校验与操作；无兼容服务端或协议版本不匹配时客户端锁定全部自动化功能，不提供原版/Servux 回退。

### 模块结构
| 模块 | 说明 |
| --- | --- |
| `common` | 纯 Java、MC 版本无关的线缆模型、协议编解码、常量（`PrinterConstants`）及单元测试 |
| `common-mc` | Fabric `CustomPacketPayload` / `StreamCodec` 桥接层（由 `server` 与 `client` 共享） |
| `server` | 固定 `26.1.2` 的无状态服务端执行引擎、权限/限流守卫与可选 QuickShulker 服务端 Mixin |
| `client` | 基于 `Fallen-Breath/preprocessor` 的 `26.1.2 / 26.2 / 26.3` 客户端，通过 `ClientPlatformAdapter` 隔离版本差异；含状态机循环队列、五大模式（`Print` / `Fluid` / `Fill` / `Mine` / `Bedrock`）、MaLiLib 配置与 HUD、可选 QuickShulker / ModMenu 兼容 |
| `client-wrapper` | 将三个版本客户端与 `common` 整合为单一通用客户端发布包 |

### 参考文档
- 架构与协议设计见 `tech.md`，当前进展与已验证状态见 `PROGRESS.md`。

## 3. 核心开发约束
- **跨版本协议安全**：自定义网络包严禁传输原生数字注册表 ID 或原版 `ItemStack` 编解码，统一使用命名空间字符串 ID 与 `common` 线缆模型；高版本客户端须预过滤 `26.1.2` 不存在的方块/物品。
- **服务端无状态与安全边界**：服务端不保存玩家打印会话状态；`Print` 模式不自动破坏错误/多余方块；自动化交互选项默认关闭，并保持防“刻意的游戏设计”维度爆炸保护。
- **多版本与可选依赖**：客户端跨版本代码在 `client/src` 主干使用 `//#if MC >= ...` 预处理指令，API 差异收敛到 `ClientPlatformAdapter`；QuickShulker / ModMenu 兼容须保持可选且不破坏未安装时的运行。
- **许可兼容**：保持 `LGPL-3.0` 许可，避免引入不兼容或不必要的重型外部依赖。

## 4. 版本号与发布管理
采用 `MAJOR.MINOR.PATCH` 三级版本号（维护于 `gradle.properties` 的 `mod_version`）：

1. **`MAJOR`**：仅在大规模重构、大幅修改协议设计或底层架构时变更；认为需要变更时须先向用户申请，**仅在用户明确认可后执行**。
2. **`MINOR`**：每次修改协议设计或数据包语义时 `+1`，作为客户端与服务端兼容性判定的主要依据。
3. **`PATCH`**：当改动仅限于客户端且不破坏服务端兼容性时 `+1`。

注意：每次用户提出新修改建议，除非是上次修改直接导致的错误的修复，否则也需要处理版本号增加。

- **服务端发布包名**：`pwt-litematica-printer-server-MAJOR.MINOR+mc26.1.2.jar`
- **客户端发布包名**：`pwt-litematica-printer-client-MAJOR.MINOR.PATCH.jar`（内含 `26.1.2`、`26.2`、`26.3` 三个版本）
- **协议版本号**：`PrinterConstants.PROTOCOL_VERSION`（服务端与客户端握手比对值）取 `MINOR`（允许为 `0`，由 `:common:test` 校验同步）。

## 5. 构建与验证命令
执行 Gradle 前先通过 `JAVA_HOME` 指向本地 JDK 25（示例为 PowerShell）：

```powershell
# 运行单元测试（common + server）
.\gradlew.bat :common:test :server:test --rerun-tasks --no-daemon

# 全模块编译并打包发布产物到 build/libs/
.\gradlew.bat assemble --no-daemon
```

代码改动完成后，应运行对应单元测试并验证多版本 `assemble` 通过，再更新 `PROGRESS.md`。
