# Light-repair

[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](https://www.gnu.org/licenses/gpl-3.0.html)
[![Minecraft](https://img.shields.io/badge/Minecraft-26.2-green)](https://minecraft.net)
[![Fabric](https://img.shields.io/badge/Mod%20Loader-Fabric-dbd0b4)](https://fabricmc.net)

修复 [ViaFabricPlus](https://modrinth.com/mod/viafabricplus) 连接基岩版（Bedrock）服务器后，Java 客户端光照被限制的问题。

> **当前分支：Max 特别版（dev/bedrock-max）** —— 面向懒人：进入基岩版服务器后<b>自动</b>重建光照，
> 无需手动敲指令；支持多线程异步扫描与光源状态持久化缓存。

## 背景

ViaFabricPlus 通过 ViaBedrock 支持连接基岩版服务器，但 ViaBedrock 目前**未实现基岩版光照的协议翻译**（源码中明确标记 `TODO: Lighting`），进入 BE 服后光照数据会被清空，导致：

- 画面整体过暗；
- 火把、萤石等发光方块不发光；
- 光照等级被锁死；
- 放置/破坏光源后光照不刷新。

本模组作为客户端（client-only）Fabric 模组，在 ViaFabricPlus 之上修复这些光照问题。

## 功能

- **自动模式（Max 版新增，默认开启）**：进入基岩版服务器后自动开始重建光照，全程静默（无 BossBar），懒人直接进服即用。
- **多线程异步扫描（Max 版新增）**：后台线程池并行扫描发光方块，主线程按量注入，避免渲染卡顿。
- **光源状态持久化缓存（Max 版新增）**：发光方块坐标按服务器地址隔离存盘，区块加载时强制覆盖，保证光源第一时间恢复，重进同服无需重新全量扫描。
- **指令驱动的一次性全量光照重建**：通过 `/lig reb` 手动触发，扫描渲染范围内已加载区块的所有发光方块，逐坐标注入光照，让火把/萤石等真实照亮周围。
- **BossBar 进度条**：指令模式重建过程中屏幕顶部显示紫色进度条 + 百分比，直观反馈进度。
- **发光方块坐标临时缓存**：首次扫描建立缓存，后续复用，避免重复扫描（重建时仍会对新加载区块做增量更新）。
- **为光影玩家准备**：重建对性能消耗较大，建议配合高渲染距离使用；光照注入走 Minecraft 原生光照引擎，与 Sodium、光影等模组兼容。
- **仅作用于 BE 连接**：通过 BE 连接检测门控，普通 Java 服 / 单人游戏完全不受影响。

## 使用方法

进入基岩版服务器后，**自动模式默认开启**，无需任何操作即可自动修复光照。

也可通过指令手动控制：

```
/lig reb           手动触发一次全量光照重建（带 BossBar 进度）
/lig auto [on|off] 开关自动模式（省略参数则切换；默认开启）
/lig status        查看自动模式、BE 连接与缓存概况
```

执行 `/lig reb` 前建议把「渲染距离」拉到最大，可获得更大的重建范围。聊天栏会给出提示与完成反馈。

## 环境要求

- Minecraft **26.2**
- Fabric Loader **0.19.3**
- ViaFabricPlus **4.6.1**
- Java **25**

## 安装

1. 安装 Fabric Loader 0.19.3；
2. 安装 ViaFabricPlus 4.6.1；
3. 将本模组 jar 放入 `.minecraft/mods/`。

## 许可证

本项目采用 [GNU General Public License v3.0](https://www.gnu.org/licenses/gpl-3.0.html)（GPL-3.0）。选择 GPL-3.0 是为了与上游依赖（ViaFabricPlus / ViaBedrock）的 GPL-3.0 保持一致，避免衍生作品许可证冲突。

## 版权

Copyright © 2026 Moxi
本项目以 GPL-3.0 授权，详见 [LICENSE](LICENSE)。
