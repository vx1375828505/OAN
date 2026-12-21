<div align="center">

**简体中文** · [English](./README.en.md)

<img src="docs/images/banner.svg" alt="OAO：Open Arc Office，手机上的 AI 长篇小说写作软件" width="100%">

# OAO

**Open Arc Office · 面向长篇网文的安卓 AI 写作工作台**

一个 AI「总管」带一支子代理写手队：拆活、派活、验收、汇报。<br>
书稿是你自己文件夹里的普通文件，每次改动都留底可退回。

[![最新版本](https://img.shields.io/github/v/release/vx1375828505/OAO?label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC&color=3B7DD8)](https://github.com/vx1375828505/OAO/releases/latest)
[![构建](https://github.com/vx1375828505/OAO/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/vx1375828505/OAO/actions/workflows/build.yml)
[![协议 GPL-3.0](https://img.shields.io/badge/%E5%8D%8F%E8%AE%AE-GPL--3.0-8A8A8A.svg)](./LICENSE)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84.svg?logo=android&logoColor=white)](#下载安装)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1-7F52FF.svg?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4.svg?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)

[下载](https://github.com/vx1375828505/OAO/releases/latest) · [功能特性](#功能特性) · [快速开始](#快速开始) · [架构](#架构概览) · [从源码构建](#从源码构建) · [更新记录](./PROGRESS.md)

</div>

---

## 目录

- [简介](#简介)
- [界面预览](#界面预览)
- [功能特性](#功能特性)
- [下载安装](#下载安装)
- [快速开始](#快速开始)
- [书稿目录约定](#书稿目录约定)
- [架构概览](#架构概览)
- [技术栈](#技术栈)
- [从源码构建](#从源码构建)
- [项目结构](#项目结构)
- [常见问题](#常见问题)
- [参与贡献](#参与贡献)
- [许可与致谢](#许可与致谢)

## 简介

长篇网文动辄几十万到上百万字，单个 AI 对话框很难撑住：上下文一长就忘设定，改坏了找不回，写完一章还得自己查前后矛盾。OAO 换了一种组织方式：

| 设计 | 做法 |
|---|---|
| **一个总管，一支队伍** | 你只和主对话里的 AI（总管）说需求。总管按固定分工表把活派给大纲、人物、伏笔、润色、审读、查矛盾 6 类子代理，收齐结果后验收并向你汇报。 |
| **书稿即文件夹** | 每本书放在你选定的手机文件夹里，全是 `.md` / `.txt` 文件，电脑上也能直接打开编辑；卸载软件不会删除书稿。 |
| **默认最小权限** | 子代理默认只读，写入哪个目录、能用哪些工具都要总管逐项授权；联网类工具必须先经你同意。 |
| **改动可追溯** | AI 覆盖正文前、你首次保存前都会自动留底，任何一次改动都能在「历史版本」里一键退回。 |

> 软件本身免费开源。写作用的大模型来自你自己配置的服务商，费用按服务商价格计算，使用时需要联网。

## 界面预览

| 与总管对话 | 书架 |
|:---:|:---:|
| <img src="docs/images/screen-chat.svg" alt="总管对话：拆活、派活、验收" width="100%"> | <img src="docs/images/screen-shelf.svg" alt="书架：每本书就是一个文件夹" width="100%"> |

| 协作动态 | 章节编辑 |
|:---:|:---:|
| <img src="docs/images/screen-board.svg" alt="协作动态：每件活一张毛玻璃卡片" width="100%"> | <img src="docs/images/screen-editor.svg" alt="编辑页：历史版本与保存提示" width="100%"> |

<p align="center"><sub>以上为毛玻璃风格界面示意图（非真机截图），真机截图待补。</sub></p>

## 功能特性

### 多代理写作

- **6 类子代理**：大纲、人物、伏笔、润色、审读、查前后矛盾。每类该读哪些资料、交付什么，由内置的角色分工表约定，总管照表派活。
- **总管模式**（会话技能中开启，默认关）：总管只负责拆活、派活、验收、汇报，不亲自写正文；写手子代理先写进 `05_草稿/`，你确认后才进入正文。
- **验收点**：派活时可附最多 6 条验收标准，子代理交付时逐条说明达到与否。
- **工具按需授权**：技能、MCP、浏览器对子代理默认关闭，派活时点名开放；子代理中途可申请，联网类申请必须由你在对话里批准。
- **协作动态**：每件派出的活一张卡，显示执行者、内容、已授权工具和状态（进行中 / 等你 / 卡住 / 完成）；可查看总管与子代理的往来原文、留言，或直接给在跑的子代理增减工具。
- **长任务不中断**：子代理上下文将满时自动压缩后继续；未完成的活跨天保留，写作页顶部提醒并可一键续派。

### 书稿与编辑

- **书架与「接着写」**：按最近动笔排序的书架，顶部直达最近编辑的章节，显示卷、章、字数统计。
- **章节编辑器**：本次新增字数、保存状态、阅读进度线、章末翻章、字号与行距实时预览。
- **专注写作模式**：一键收起顶栏、底栏和系统状态栏，只留正文。
- **历史版本**：AI 覆盖正文、编辑页首次保存、查找替换前都会自动留底；被其他来源改过时保存前会提醒。
- **本章查找替换**：实时统计命中数、标出位置、全部替换（替换前自动留底）。
- **章节排序**：工作区的书可上移 / 下移章节，章节历史版本随之迁移。
- **导出全书**：按卷章顺序合成一个 `.txt`，通过系统分享面板保存或发送。
- **人物关系图与伏笔表**：人物关系以图谱展示，点选人物高亮其关系；伏笔从埋设到回收全书可查。

### 写作辅助

- **25 套网文流派**：都市、玄幻、悬疑、年代、言情、规则怪谈、洪荒、修仙等，每套是一份写法要点，可套用到当前作品；另含「番茄写作课要点」（默认关）。
- **写作插件包**：悬疑、玄幻、言情女频、都市、年代 5 个题材包，一键安装对应流派技能与快捷指令，卸载时未改动的文件自动归档。
- **本书规矩常驻**：书根的 `00_项目铁律.md` 自动带入系统提示（最多 4000 字），子代理同样遵守。
- **快捷指令**：输入框打 `/` 调出「写下一章、去 AI 味、审本章、更新记忆」，也可在书内 `快捷指令/` 目录自定义。
- **写后自检**：每次写入正文后自动附上字数变化、AI 味、章尾钩子、禁词检查，只提示不改稿。
- **固定写章流程**：理解要求 → 收资料 → 细纲 → 正文 → 自审 → 润色 → 交付，每步留存，可中断续写。

### 模型接入

- **多服务商**：OpenAI 及兼容接口（含国内中转）、Anthropic、Google Gemini、OpenRouter、xAI、Kimi Code。
- **模型分组与出错处理**：429 限流先在同一模型上按 `Retry-After` 或 2 / 6 / 15 秒退避，仍失败再切换；401 / 403 不盲目换模型，直接提示密钥或权限问题；请求本身被拒（400 等）显示服务商原话。
- **提示缓存分层**（Anthropic 接口）：固定的人设、工具说明、本书规矩放在前段打缓存标记，变化的内容放在末尾，减少重复计费。

### 界面与体验

- **毛玻璃主题**：全应用采用半透明毛玻璃卡片与斜向镜面毛边描边（液态玻璃风格近似实现），支持深浅色模式；原宣纸朱砂色板代码仍保留，供后续可选主题使用。
- **22 种界面语言**：简体中文、繁体中文、英语，以及日、韩、德、法、西、俄、葡（巴西）、意、荷、波兰、捷克、匈牙利、罗马尼亚、克罗地亚、土耳其、波斯、泰、印尼、马来、菲律宾语（非中英文为机器翻译，欢迎校对）。
- **报错日志**：常开、只记错误、自动脱敏，可在 设置 › 日志 中查看、复制、导出。

### 安全与隐私

- AI 读写文件限定在书所在的挂载目录内，路径中的 `..` 和指向外部的符号链接都无法越界，读不到应用自身配置。
- 正文保存为原子写入，中途出错不会留下半截文件。
- 携带密钥的请求若误用公网 `http://` 地址，会在发出前被拦截；局域网与本机地址正常放行，便于接入本地模型。
- 网页链接无法在内置终端中静默执行命令；定时任务的闹钟广播不能被其他应用伪造。

## 下载安装

1. 前往 [Releases](https://github.com/vx1375828505/OAO/releases/latest) 下载最新版本安装包（如 `OAO-v<版本号>-build<编号>.apk`）。
2. 在手机上打开安装包；首次安装需允许「安装未知来源应用」。
3. 系统要求：**Android 8.0（API 26）及以上**。

<details>
<summary><b>开发版（main 分支最新构建）</b></summary>

1. 登录 GitHub，打开 [Actions › build](https://github.com/vx1375828505/OAO/actions/workflows/build.yml)。
2. 选最近一次成功（✅）的 `main` 运行，在页面底部 **Artifacts** 下载对应调试安装包产物并解压。
3. 开发版保留 30 天，签名与正式版不同，可能需要先卸载正式版。书稿在你自己的文件夹里，卸载不受影响。

</details>

## 快速开始

1. **配置模型**：设置 → AI 服务商 → 添加，填写接口地址和密钥。
2. **新建作品**：作品页 → 新建作品。首次需选择一个手机文件夹，软件会在其中生成新书目录（见下节）。
3. **开始写作**：新建对话并绑定这本书，直接说「帮我写第一章」。希望严格分工时，在会话技能里打开「总管模式」。

## 书稿目录约定

新建的书自动生成 13 个文件：

| 路径 | 用途 |
|---|---|
| `00_项目铁律.md` | 本书的硬性规则，每次都会带给 AI |
| `01_项目中枢/` | 项目核心、日志、写章场景卡、剧情记忆（当前卷、人物状态、时间线、伏笔表） |
| `02_核心资料库/` | 世界观、全书大纲、卷纲 |
| `03_正文/` | 正文章节，从 `第001章：开篇` 起 |
| `04_人物卡/` | 人物卡模板 |
| `05_草稿/` | AI 稿件先落地于此；`改稿前/` 存放历史版本 |
| `07_参考资料/` | 收集的参考资料 |
| `99_历史归档/` | 停用的内容移入此处，不直接删除 |

旧版目录名仍可识别，无需迁移。

## 架构概览

```mermaid
flowchart TB
    U["作者"] -->|需求 / 拍板| S["总管（主会话 AI）"]
    S -->|派活 · 授权工具与写入目录 · 验收点| A["子代理<br/>大纲 · 人物 · 伏笔 · 润色 · 审读 · 查矛盾"]
    A -->|交付 · 申请工具| S
    S -->|汇报 / 提问| U
    S & A --> T["小说工具<br/>novel_write · novel_review · novel_polish · 记忆 / 图谱"]
    T --> W[("书稿工作区<br/>用户文件夹中的 .md / .txt")]
    S & A -.->|记录往来| C["协作动态"]
    S & A --> P["模型服务商<br/>分组 · 退避 · 缓存"]
```

分层上，OAO 在 OpenMinis 基座之上增加小说领域层：

| 层 | 职责 | 位置 |
|---|---|---|
| 界面层 | 书架、目录、编辑器、协作动态、关系图（Jetpack Compose） | `ui/novel/` |
| 领域层 | 作品 / 卷 / 章模型、工作区读写、历史版本、导出、查找、插件包（纯 Kotlin，可单测） | `core/novel/` |
| 工具层 | 供 AI 调用的小说工具与协作工具 | `tools/` |
| 代理运行时 | 子代理派发、权限门、压缩、续派 | `agent/` |
| 模型层 | 多服务商接入、分组回退、出错策略、提示缓存 | `provider/` |
| 基座能力 | 沙盒与终端、MCP、内置浏览器（GeckoView）、定时任务、备份（rclone） | OpenMinis |

## 技术栈

| 类别 | 选型 |
|---|---|
| 语言 | Kotlin 2.1 |
| UI | Jetpack Compose（BOM 2025.09）· Material 3 |
| 数据 | Room 2.6 · kotlinx.serialization |
| 网络 | OkHttp 4.12（含 SSE 流式） |
| 构建 | Gradle · Android Gradle Plugin 8.7 · KSP |
| 原生 | NDK / CMake（终端桥接、分词、崩溃处理）· Go + gomobile（rclone） |
| 平台 | minSdk 26 · targetSdk 35 · compileSdk 36 |
| CI / 发布 | GitHub Actions：推送与 PR 自动编译并跑单测；推 `v*` 标签自动签名发布 |

## 从源码构建

> 本项目约定**以 CI 为准**：编译与单元测试由 GitHub Actions 完成（[`build.yml`](.github/workflows/build.yml)），发版由 [`release.yml`](.github/workflows/release.yml) 在推送 `v*` 标签时执行。本地构建步骤供参考。

**环境要求**：JDK 17+、Android SDK（compileSdk 36）、NDK、Go 1.25+ 与 `gomobile`。

<details>
<summary><b>本地构建步骤</b></summary>

> 首次构建前必须先生成 `rclone.aar`（备份功能依赖它，属构建产物，不入库；Gradle 从 `app/libs/` 读取）。

```bash
git clone https://github.com/vx1375828505/OAO
cd OAO

# 生成 rclone.aar（与 CI 同一脚本）
go install golang.org/x/mobile/cmd/gomobile@latest
gomobile init
export ANDROID_NDK_HOME=/path/to/Android/Sdk/ndk/<版本>
deps/build_rclone_android.sh
cp deps/build/rclone/rclone.aar app/libs/

# Debug 包（github / store 两个风味）
./gradlew assembleDebug
# 产物：app/build/outputs/apk/{github,store}/debug/

# 单元测试
./gradlew :app:testGithubDebugUnitTest

# Release 包（需自备签名配置，见 keystore.properties.example 与 scripts/sign.sh）
./gradlew :app:assembleGithubRelease
```

两个风味：`github`（默认，开启自动更新检查与站内安装）和 `store`（关闭自动更新检查），差异见 `BuildConfig.SELF_UPDATE` / `AUTO_UPDATE_CHECK` / `IN_APP_INSTALL`。

</details>

## 项目结构

| 路径 | 内容 |
|---|---|
| `app/src/main/java/com/ai/assistance/quro/core/novel/` | 小说领域模型与规则 |
| `app/src/main/java/com/ai/assistance/quro/tools/` | 小说工具实现与注册 |
| `app/src/main/java/com/ai/assistance/quro/ui/novel/` | 写作界面；`NovelDesign` / `NovelTheme` 统一颜色与尺寸 |
| `app/src/main/assets/skills-novel/` | 内置技能：25 套流派、`novel-writing`（含子代理分工表）、`novel-supervisor`（总管模式）、`tomato-craft` |
| `app/src/main/assets/novel-preset/` | 新书模板 |
| `docs/plan-v1.1/` | 《OAO 软件改造计划书》（原 OAN） |
| `docs/design/` | 界面设计规范、模型组规范 |
| `docs/progress/` | 阶段说明、交接文档、真机验收清单 |
| [`PROGRESS.md`](./PROGRESS.md) | 唯一进度记录：需求登记、未修复事项、每次改动明细 |
| [`PROJECT_RECORD.md`](./PROJECT_RECORD.md) | 项目总档案 |

## 常见问题

**要花钱吗？** 软件免费。AI 费用由你配置的模型服务商收取。

**书稿存在哪里，会丢吗？** 存在你选定的手机文件夹里，是普通文件，卸载软件不会删除。建议定期备份整个文件夹。

**不联网能用吗？** 调用 AI 写作需要联网；阅读和手动编辑不需要。

**有电脑版吗？** 目前只有安卓版。书稿是普通文件，可以在电脑上直接查看和编辑。

**界面是中文的吗？** 界面支持 22 种语言；内置的写作技能和流派要点以中文网文为对象编写。

## 参与贡献

欢迎提交 Issue 和 Pull Request。提交前请阅读 [`AGENTS.md`](./AGENTS.md) 与 [`ENGINEERING_CONVENTIONS.md`](./ENGINEERING_CONVENTIONS.md)，要点：

- 编译与测试以 CI 结果为准，PR 需通过 `build` 检查。
- 基座代码（OpenMinis 部分）改动尽量小，并以 `[T-xxx]` 注释标明。
- 不提交二进制产物、预编译原生库和签名凭证（`keystore.properties`、`*.jks`、`*.p12`）。
- 提交信息格式：`[T-xxx] 模块: 描述`；每次改动在 `PROGRESS.md` 记录原因与内容。

## 许可与致谢

- 本项目以 **GPL-3.0** 发布，见 [`LICENSE`](./LICENSE)。
- OAO 是 **[OpenMinis](https://github.com/OpenMinis/OpenMinis)**（安卓 AI Agent 基座，GPL-3.0）的衍生作品：终端、脚本引擎、工具运行时、插件、记忆与通用对话界面来自 OpenMinis，本项目在其上增加小说工作流、工具、技能、子代理与写作界面。
- **ZorvAI**（Apache-2.0）是本项目早期（2026-11-07 前）的基座，其版权与归属声明完整保留在 [`NOTICE`](./NOTICE)。
- [`NOTICE`](./NOTICE) 同时保留全部第三方组件（GeckoView、MIT / Apache-2.0 组件等）的归属清单。
- 界面视觉范式参考 OpenMinis 的 iOS 实现，只取布局与数值，实现独立编写，未复制其代码或素材。
- 领域信息架构参考 **novelIDE**（MIT），未移植其代码。
- 项目沿革：原代号 PenAi，2026-10-22 改名 Anise Write，2026-11-07 起用全称 OpenAnise-Novel，2026-12-11 起仓库与软件简称 OAN；随后仓库与软件名更新为 **OAO（Open Arc Office）**，安卓包名不变，可覆盖升级。
