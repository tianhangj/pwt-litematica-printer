# PWT Litematica Printer

基于 Fabric 的 Litematica 配套服务端投影打印机模组。通过伴生服务端执行权威校验与操作，在保证原版规则与并发安全的前提下提升投影建造效率（未检测到兼容服务端或协议不匹配时客户端会自动锁定全部自动化功能）。

## 支持版本与依赖

- **运行环境**：Java 25、Fabric Loader `>= 0.19.3`
- **服务端**：固定 Minecraft `26.1.2`
  - 必需：Fabric API
  - 可选：QuickShulker
- **客户端**：Minecraft `26.1.2` / `26.2` / `26.3`（通用单包，高版本可通过 ViaVersion 连接 `26.1.2` 服务端；`26.1.2` 客户端内嵌服务端支持单人模式）
  - 必需：Fabric API、MaLiLib、Litematica
  - 可选：QuickShulker、ModMenu

## 主要功能

- **五大工作模式**：打印（`Print`，不自动破坏错误/多余方块）、排流体（`Fluid`）、填充（`Fill`）、挖掘（`Mine`）、破基岩（`Bedrock`）。
- **高性能与安全校验**：无状态服务端权威校验与批量放置、客户端动态在途队列与单一专用快捷栏槽位调度、QuickShulker 并发防刷/防吞物品兼容。
- **实用细节**：空潜影盒保护、浮空蜡烛、默认关闭的自动化交互（炼药锅、点火、去皮、催熟等）与防“刻意的游戏设计”维度爆炸拦截。
- **配置与界面**：MaLiLib 配置面板（默认快捷键 `P + C`，总开关 `Caps Lock`）、支持拼音/模糊搜索的可视化方块选择器、状态 HUD 与右下角缺失方块记录。

## 安装

- **服务端**：将 `pwt-litematica-printer-server-<MAJOR>.<MINOR>+mc26.1.2.jar` 放入服务端 `mods/` 目录。
- **客户端**：将 `pwt-litematica-printer-client-<MAJOR>.<MINOR>.<PATCH>.jar` 放入客户端 `mods/` 目录（同时适配 `26.1.2`、`26.2`、`26.3`）。

> 服务端与客户端通过 `MINOR` 协议版本号校验兼容性，请确保双端版本匹配。

## 从源码构建

需要 **JDK 25**（通过 `JAVA_HOME` 指定）：

```bash
# 运行单元测试
./gradlew :common:test :server:test

# 编译并打包服务端与通用客户端发布包到 build/libs/
./gradlew assemble
```

## 开源协议

本项目基于 [LGPL-3.0](LICENSE) 协议发布。
