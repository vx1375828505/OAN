<div align="center">

<img src="docs/images/banner.svg" alt="OpenAnise-Novel：手机上的 AI 写小说软件" width="100%">

**一个人工智能「总管」，带一支写手队，替你把长篇小说写出来、写对、写完。**

你只管提要求——它拆活、派活、验收、向你汇报；写坏了能退回，AI 不能乱动你的稿子。

[⬇️ 免费下载](https://github.com/vx1375828505/OpenAnise-Novel/releases/latest) · [能做什么](#能做什么) · [三步上手](#三步上手) · [常见问题](#常见问题) · [更新记录](./PROGRESS.md)

> **🧑‍💼 一个总管，一支队伍** —— 不再是一个对话框硬扛百万字
> **📂 你的稿子，永远是普通文件** —— 存在你选的文件夹里，卸载也不丢
> **↩️ 改坏了，一键退回** —— 每次动正文先留底，别怕 AI 乱改
> **🖋 25 套网文流派** —— 都市、玄幻、悬疑、年代… 一句话套用

[![最新版本](https://img.shields.io/github/v/release/vx1375828505/OpenAnise-Novel?label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC&color=B5402E)](https://github.com/vx1375828505/OpenAnise-Novel/releases/latest)
[![安卓 8.0 以上](https://img.shields.io/badge/%E5%AE%89%E5%8D%93-8.0%20%E4%BB%A5%E4%B8%8A-3DDC84.svg)](#下载安装)
[![开源协议 GPL-3.0](https://img.shields.io/badge/%E5%BC%80%E6%BA%90-GPL--3.0-8A8A8A.svg)](./LICENSE)

</div>

---

## 这是什么

写长篇网文，一个 AI 对话框往往不够用：聊久了会忘设定，改坏了找不回，一章写完还得自己查前后矛盾。这个软件的做法是：

- **一个总管，几个助手。** 你只跟主对话里的 AI（总管）说要什么。总管把活拆开，派给大纲、人物、伏笔、润色、审读、查矛盾这 6 种助手（下文叫「子代理」）分头去做，做完由总管收齐、汇报给你。
- **书就是一个普通文件夹。** 书放在你自己选的手机文件夹里，全是 `.md` / `.txt` 文件，电脑上也能直接打开改。
- **改坏了能退回，AI 不能乱动。** 每次覆盖正文前先存旧版；子代理默认只能看不能改，工具也要总管点名才给。

> 软件本身免费开源。写作用的 AI 来自你自己填的大模型服务（按服务商的价钱算），所以用的时候要联网。

## 截图

| 你只跟总管说话 | 书本是一个普通文件夹 |
|:---:|:---:|
| <img src="docs/images/screen-chat.svg" alt="总管聊天 · 拆活派活验收" width="100%"> | <img src="docs/images/screen-shelf.svg" alt="书架 · 书就是文件夹" width="100%"> |

| 一件活一张卡，全程可见 | 改稿能退回，保存盖「存」印 |
|:---:|:---:|
| <img src="docs/images/screen-board.svg" alt="协作动态 · 一条龙可查" width="100%"> | <img src="docs/images/screen-editor.svg" alt="编辑页 · 朱砂印 + 历史版本" width="100%"> |

<p align="center"><sub>上图为软件界面仿制图（朱砂红 · 宣纸质感）。真机截图待发布后替换。</sub></p>

## 下载安装

1. 打开 [发布页](https://github.com/vx1375828505/OpenAnise-Novel/releases/latest)，下载 `app-signed.apk`（正式版，约 40 MB）。
2. 在手机上点开这个文件安装。第一次会问「是否允许安装未知来源的应用」，选允许。
3. 需要 **安卓 8.0 或更新** 的手机。

<details>
<summary><b>想抢先用最新功能？下载测试版</b></summary>

下面标着 🆕 的功能是 2026 年 12 月 9～10 日新加的，还没进正式版，要用测试版：

1. 登录 GitHub，打开本仓库的 [Actions 页面](https://github.com/vx1375828505/OpenAnise-Novel/actions/workflows/build.yml)（这里是云端自动打包的地方）。
2. 点最近一次带绿色 ✅ 的记录，翻到最下面 **Artifacts**，下载 `openanise-novel-debug-apk`（一个压缩包，解开就是安装包）。
3. 测试版只保留 30 天；它和正式版签名不同，可能要先卸掉正式版才装得上。你的书放在自己选的文件夹里，卸载软件不会删掉。

</details>

## 三步上手

1. **填 AI 服务**：设置 →「AI 服务商」→ 添加，填上大模型的接口地址和密钥。OpenAI、Claude、Gemini 这几种格式都支持，国内的中转服务也行。
2. **建一本书**：作品页 → 新建作品。第一次会让你先选一个手机上的文件夹，书就放在那里，软件会铺好新书的目录（见下面「新书目录」）。
3. **开始写**：开一段对话，把这本书绑上，直接说「帮我写第一章」。想让 AI 严格按「总管派活、自己不动笔」来，就在对话的技能里打开「总管模式」。

## 能做什么

### 🧑‍💼 总管带助手写书

- **6 种子代理**：大纲、人物、伏笔、润色、审读、查前后矛盾。每种该看哪几份资料、交什么，有一张固定的分工表，总管照表派活。
- **子代理默认只能看**：要往哪个文件夹写东西，必须由总管单独授权。
- 🆕 **工具默认全关**：技能、外接服务（MCP）、浏览器，子代理一开始都用不了，总管派活时点名给哪个才有哪个。干到一半缺工具可以申请；要联网的，必须先在对话里问你，你点头才批。
- 🆕 **总管模式**（默认关，在对话的技能里打开）：总管只拆活、派活、验收、汇报，自己不写正文。正文由写手子代理先写进 `05_草稿`，你同意后才搬进正文。
- 🆕 **不会写到一半卡死**：子代理的对话快装满时，会自动压缩前面的内容再接着干。
- 🆕 **隔天接着干**：上次有没做完的活，打开写作页顶部会提醒，一键回到那段对话让总管继续。

### 🤝 协作动态 🆕

首页顶栏、书本图标旁边。每件派出去的活一张卡：谁在做、做什么、给了哪些工具、现在怎样（进行中 / 等你 / 卡住 / 完成）。点开能看总管和子代理之间的原话往来，这些由系统自动记录，你也可以在卡上留言，总管下次回话时会看到。还在干活的子代理，你也可以直接在卡片上给它加减工具。需要你拍板的问题不放这里，照常在对话里弹出来问你。

### 📂 新书目录 🆕

新建的书自动铺好 13 个文件，打开就能填：

| 文件 / 文件夹 | 放什么 |
|---|---|
| `00_项目铁律.md` | 这本书的硬规矩，AI 每次都会带着 |
| `01_项目中枢/` | 项目核心、日志、写新章的场景卡、剧情记忆（当前卷、人物状态、时间线、伏笔表） |
| `02_核心资料库/` | 世界观、全书大纲、卷纲 |
| `03_正文/` | 正文，从「第001章：开篇」开始 |
| `04_人物卡/` | 人物卡模板 |
| `05_草稿/` | AI 写的稿子先放这里 |
| `07_参考资料/` | 你收集的参考资料 |
| `99_历史归档/` | 不用的旧东西挪进来，不直接删 |

老书原来的目录名照样能认，不用改。

### ✍️ 写作帮手

- 🆕 **改稿能撤回**：AI 覆盖正文前、你在编辑页第一次保存前，都会先把旧版存进草稿文件夹里的 `改稿前/`。编辑页 ⋯ →「历史版本」，点一条就退回。别处（比如 AI）改过这章、你又在编辑页保存时，会先提醒你。
- 🆕 **本书规矩常驻**：书里的 `00_项目铁律.md` 会自动带给 AI（最多 4000 字），子代理也带，不用每次重复交代。
- 🆕 **快捷指令**：输入框打 `/`，就有「写下一章、去 AI 味、审本章、更新记忆」，也能在书里 `快捷指令/` 文件夹放自己的（文件名 = 指令名，内容 = 要说的话）。
- 🆕 **写完自动检查**：AI 每写进一章，自动附一份小检查：字数变化、AI 味、章尾有没有钩子、有没有用到禁词（书里有 `禁词表.txt` 才查），只提醒不动手改。
- 🆕 **写作插件包**：作品页 ⋯ →「写作插件包」，悬疑、玄幻、言情女频、都市、年代 5 个题材包，一键装上对应的流派技能和题材快捷指令，卸下时没改过的文件挪进历史归档。
- **25 套网文流派**：都市、玄幻、悬疑、年代、言情、规则怪谈、洪荒、修仙等，每套是一份写法要点，可套用到当前的书。另有一份「番茄写作课要点」（默认关）。
- **写一章的固定流程**：理解要求 → 收资料 → 细纲 → 正文 → 自审 → 润色 → 交付。每一步都存下来，中途退出也能接着来。
- **人物关系图 / 伏笔表**：人物之间的关系画成图，点一个人高亮这个人的关系；伏笔从埋下到回收全书可查。

### 🖌 朱砂红界面 🆕

小说页面的主色从蓝色换成朱砂红，加了几处小动效：书名一个字一个字像墨迹晕开、书架上的书依次浮现、点开一本书时目录页从中间放大浮出、编辑页保存成功盖一个朱砂「存」字小印、协作动态里展开结果时一个字一个字打出来。聊天和设置页面不变。

### 🔒 安全

- 🆕 AI 读写文件跳不出书所在的文件夹，读不到软件自己的配置（里面有你的密钥）。
- 🆕 保存是「一步到位」：写到一半出错，不会留下半截正文。
- 🆕 如果 AI 服务地址误写成不加密的 `http://`，带密钥的请求会在发出前被拦下并提示改成 `https://`；家里局域网的地址（比如以后接电脑上的本地模型）照常放行。
- 🆕 网页上的链接不能偷偷在软件的终端里执行命令。

## 常见问题

**要花钱吗？** 软件免费。AI 的费用按你填的大模型服务商收。

**书存在哪？会不会丢？** 存在你自己选的手机文件夹里，就是普通文件。卸载软件不会删它们。建议定期把整个文件夹拷到电脑或网盘。

**不联网能用吗？** 写作要调 AI，需要联网；只是看书、改书不需要。

**能在电脑上用吗？** 目前只有安卓版。书是普通文件，可以拿到电脑上看和改。

---

## 给开发者

> 📌 **AI 接手 / 看进度先读 [PROGRESS.md](./PROGRESS.md)**（唯一进度记录，避免全仓扫描）；项目总档案见 [PROJECT_RECORD.md](PROJECT_RECORD.md)。

本项目在 **[OpenMinis](https://github.com/OpenMinis/OpenMinis)**（安卓 AI Agent 基座，GPL-3.0）之上改造，用 Kotlin + Jetpack Compose 编写。基座提供终端、脚本引擎、工具运行时、插件、记忆与通用对话界面；本项目加的是小说相关的工作流、工具、技能、子代理和写作界面。原代号 PenAi，2026-10-22 改名 Anise Write，2026-11-07 改名 OpenAnise-Novel（安卓包名不变，保证能覆盖升级）。

<details>
<summary><b>目录速览</b></summary>

| 路径 | 内容 |
|---|---|
| `app/src/main/java/com/ai/assistance/quro/core/novel/` | 小说的数据和规则：作品/卷/章、资料、图谱、写章流程、新书模板、插件包（纯 Kotlin，可单测） |
| `app/src/main/java/com/ai/assistance/quro/tools/` | 小说工具（`novel_write` / `novel_review` / `novel_polish` / 记忆与图谱等）的实现与注册 |
| `app/src/main/java/com/ai/assistance/quro/ui/novel/` | 写作界面、协作动态、关系图；`NovelDesign` 统一管颜色和尺寸 |
| `app/src/main/assets/skills-novel/` | 内置技能：25 套流派、`novel-writing`（含子代理分工表）、`novel-supervisor`（总管模式）、`tomato-craft` |
| `app/src/main/assets/novel-preset/` | 随软件分发的新书模板 |
| `docs/plan-v1.1/` | 《OpenAnise-Novel 软件改造计划书》 |
| `docs/design/` | 界面设计规范、模型组规范 |
| `docs/progress/` | 阶段说明、交接文档、真机验收清单 |

</details>

<details>
<summary><b>从源码构建</b></summary>

### 系统要求

- **Android 8.0+（API 26+）** 设备
- **开发机**：JDK **17+**、Android SDK（compileSdk 36 / minSdk 26）、**NDK**（gomobile 交叉编译 rclone 用）、**Go 1.25+** 与 `gomobile`（生成 `rclone.aar`）

### 构建

> ⚠️ **首次构建必须先编 `rclone.aar`**：备份功能依赖它，而它是构建产物、不进仓库（Gradle 以 `flatDir` 从 `app/libs/` 读）。不编这一步，`:app:assembleDebug` 会因找不到 `rclone` 依赖失败。

```bash
# 1. 克隆仓库
git clone https://github.com/vx1375828505/OpenAnise-Novel
cd OpenAnise-Novel

# 2. 准备环境
#    - 安装 JDK 17+，在 local.properties 写 sdk.dir=/path/to/Android/Sdk
#    - 装 NDK，并确保 Go 1.25+ 在 PATH

# 3. 生成 rclone.aar（与 CI 同一脚本）
go install golang.org/x/mobile/cmd/gomobile@latest
gomobile init
export ANDROID_NDK_HOME=/path/to/Android/Sdk/ndk/<版本>
deps/build_rclone_android.sh          # 产出 deps/build/rclone/rclone.aar
cp deps/build/rclone/rclone.aar app/libs/

# 4. 构建 debug 包（github + store 两个风味，产物各一份）
./gradlew assembleDebug
#    产物：app/build/outputs/apk/{github,store}/debug/app-*-debug.apk

# 5. 构建 release 包（需自备签名配置，凭证与 scripts/sign.sh 对齐）
./gradlew :app:assembleGithubRelease
#    产物：app/build/outputs/apk/github/release/app-github-release.apk

# 清理
./gradlew clean
```

> 风味只有两个：`github`（`isDefault`，开自动更新检查与站内安装）和 `store`（关自动更新检查），差异在 `BuildConfig.SELF_UPDATE` / `AUTO_UPDATE_CHECK` / `IN_APP_INSTALL`。正式发布走 `scripts/sign.sh`（幂等校验/补签）与 tag 触发的 release workflow。


### 云端打包（CI）

`build` 工作流在每次推送到 `main` / `feature/**` 等分支后自动执行：编 debug 包（github + store 两个风味）→ 跑单测 → 上传安装包（Artifacts，保留 30 天）。打 `v*` 标签会触发签名发布，产物挂到 [发布页](https://github.com/vx1375828505/OpenAnise-Novel/releases)。工程约定：本地不构建，编译和测试一律以 CI 为准。

</details>

<details>
<summary><b>文档索引</b></summary>

| 文档 | 内容 |
|---|---|
| [`docs/plan-v1.1/plan.md`](docs/plan-v1.1/plan.md) | 《OpenAnise-Novel 软件改造计划书》：目标形态、能力裁剪清单、界面路线 |
| [`docs/design/OpenAnise-Novel_UI_SPEC.md`](docs/design/OpenAnise-Novel_UI_SPEC.md) | 手机界面设计规范 |
| [`docs/design/ModelGroup_SPEC.md`](docs/design/ModelGroup_SPEC.md) | 模型组 / 写作档规范（按任务选模型） |
| [`docs/progress/ACCEPTANCE_CHECKLIST.md`](docs/progress/ACCEPTANCE_CHECKLIST.md) | 真机验收清单 |

</details>

## 许可与归属

- OpenAnise-Novel 是 **OpenMinis**（GPL-3.0）的衍生作品：基座代码来自 OpenMinis，本项目整体以 **GPL-3.0** 发布（见 [`LICENSE`](./LICENSE)）。
- **ZorvAI**（Apache-2.0）是本项目早期（2026-11-07 前）的基座。因其为 Apache-2.0 许可，转为 GPL-3.0 发布时**保留其全部版权与归属声明**，见 [`NOTICE`](./NOTICE) 第一段。
- **NOTICE** 完整保留上游（OpenMinis / ZorvAI）与全部第三方组件（GeckoView / MIT / Apache-2.0 等）的归属清单。GPL-3.0 不排斥附带不同许可证的第三方组件——只要它们自身许可允许再分发，其声明即照原样保留。
- 界面**视觉范式**参考 OpenMinis 的 iOS 侧实现（`src/ios/`）：**只取布局与数值**（分组列表、inset 分隔线、去饱和 iOS 蓝、彩色圆角图标），实现独立编写，**未复制其代码或素材**；这些数值收敛在 `NovelDesign`（`design_tokens.json` 为数值真相源）。视觉范式不构成 GPL-3.0 意义上的「衍生」，但承 GPL 发布更稳，故不拆分许可。
- 领域资产来源 **novelIDE**（MIT）：仅参考其**信息架构与交互范式**，**未移植其 Flutter 代码**；若后续引入代码，须按 MIT 要求保留版权声明。

## 参与贡献

Issue 与 PR 欢迎。改动请遵守：本地不提交二进制产物与预编译原生库（两个风味都不得提交预编译二进制）、不提交签名凭证（`keystore.properties` / `*.jks` / `*.p12` 一律不入库）、提交信息采用 `[T-xxx] 模块: 描述` 格式。

## 关键词

网文写作 AI · AI 写小说 · Android AI Agent · 手机写小说 · 章节工作流 · 人物关系图谱 · 伏笔管理 · 番茄小说创作 · Jetpack Compose · 大模型写作
