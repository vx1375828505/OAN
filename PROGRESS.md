# 📌 项目进度 · PROGRESS

> **AI 接手指引：先读本文件，不要全仓扫描。**
> 本文件是唯一进度真相源；技术细节再看 [PROJECT_RECORD.md](./PROJECT_RECORD.md)。
> **⚠️ 记忆系统由用户主动关闭——不要写入会话记忆，进度一律落到本文件。**

---

## 🔀 当前主任务：基座迁移 ZorvAI → OpenMinis（2026-11-07 进行中）

> **ZorvAI 基座全部弃用**（含参考价值），新基座 = [OpenMinis](https://github.com/OpenMinis/OpenMinis)。
>
> **2026-11-07 改名**：Anise Write → **OpenAnise-Novel**（GitHub 仓库名已改，旧名 302 跳转；包名 `com.ai.assistance.quro`、签名、`assets/skills/penai` 资产路径均不变）。

### 已锁定决策（用户 11-05 授权决定，不再确认）

| 决策 | 结论 | 含义 |
|---|---|---|
| 许可证 | **GPL-3.0** | OpenMinis 本身 GPL-3.0，换基座后本项目随改为 GPL-3.0 |
| 包名/签名 | **沿用 `com.ai.assistance.quro`** | 老用户可直接升级，签名不变 |
| 移植范围 | **减量移植 6 块** | 只搬真正有价值的：一致性检查 / RRF 记忆检索 / 润色去AI味 / 标题爽点水文报告 / 25流派+6子代理技能包 / 关系图 v2；其余交给 OpenMinis 原生文件工具 |

### 已完成（迁移里程碑）

| # | 事项 | 状态 | 位置/证据 |
|---|------|------|-----------|
| 1 | OpenMinis 源码拉取 | ✅ | `/var/minis/mounts/Ai/OpenMinis`（124MB，src/android 单模块 `:app`，1497 kt / 40万行，v1.15，compileSdk 36） |
| 2 | deps submodule 补齐 | ✅ | `deps/ish-arm64`(25MB) + `deps/proot`(2.2MB)，codeload 拉取（github.com 直连不通时用） |
| 3 | 包名批量替换 | ✅ | 762 个文件 `com.openminis.app` → `com.ai.assistance.quro`；`build.gradle.kts` namespace/applicationId 已改 |
| 4 | 源码目录统一 | ✅ | `com/openminis/app/` → `com/ai/assistance/quro/` |
| 5 | 零耦合写作域文件拷贝 | ✅ | 17 文件 / 4509 行进 `minis-base/app/src/main/java/com/ai/assistance/quro/`（数据层/资料库/伏笔图谱/记忆双轨 RRF/工作流/子代理匹配器） |
| 6 | **NovelTools.kt 首块落地** | ✅ | 201 行：`novel_write` 复合工具（list/read/write/search/stats/rule/backup 七个 action），直接操作 `/var/minis/mounts/小说/小说项目/` 的 .txt 章节，走 `PRootKernel.resolveSessionHostPath` 解析路径 |
| 7 | 工具注册到 OpenMinis | ✅ | `AgentTools.kt:59 add(NovelTools.definition())` + `ChatViewModel.kt:14153 NovelTools.NAME -> NovelTools.execute(...)` + import |

### 工作区布局

```
/var/minis/workspace/anise-v2/
├── minis-base/     ← OpenMinis 源码（已改包名）+ NovelTools.kt + 17 个写作域文件
├── minis-shared/
└── minis-deps/
```

### 待办（下一步）

| # | 事项 | 说明 |
|---|------|------|
| 1 | **编译验证**（CI） | NovelTools.kt 改动尚未过编译；本地不能编译，推 GitHub 让 CI 跑 `:app:assembleDebug` |
| 2 | 后续 5 块移植 | 一致性检查 / RRF 检索 / 润色去AI味 / 报告类 / 流派技能包 / 关系图（NovelTools 只解决了「文件读写」这一层） |
| 3 | UI 玻璃毛边 | iOS 端玻璃效果 → Android Compose 移植（OpenMinis iOS 侧参考 `src/ios/`） |
| 4 | GPL-3.0 换证 | LICENSE/NOTICE/README 许可声明改写 |
| 5 | 签名 + 发布 | 沿用老签名（4 Secret + tag） |

### 🔧 工程侧缺口与已补齐项（2026-11-07 19:30）

**CI 缺口（待办 #1 卡死的真根因）**：迁移分支曾**没有 `.github/workflows`**（main 也已被 6c4f8f06 清空；上游 OpenMinis 自身无 CI）→ 推分支根本不触发构建。
→ `ci-setup` 分支已补齐：Go 1.25 gomobile 现构 `rclone.aar`（产物不入库，`deps/rclone-mobile` 595K 已搬）+ 适配新基座的 `build.yml`（触发含 minis-migration；风味 github/store 单测任务名 `testGithubDebugUnitTest`/`testStoreDebugUnitTest`；保留 CMake 3.22.1 + NDK 27；删除 ZorvAI 时代的占位 keystore）。采用：`git merge ci-setup`。**首次编译验证 run 已在 ci-setup 上触发，结论查 Actions 页。**

**产品身份**：全分支 23 个语言包 `app_name` 原本仍是 `Minis`（装出来叫 Minis）。
→ `polish` 分支已改 `app_name`×23 + `rootProject.name` + 2 处自称注释；包名 `com.ai.assistance.quro`、`minis://` 协议（530 处）、上游标识符（MinisApp/Theme.Minis）与 20 个非中文语言包译文**刻意不动**（保上游可合并）。默认+中文用户文案 228 行（Tier 2）待用户决定。改名脚本：`/sdcard/Ai/Anise Write/rename-to-openanise-novel.sh`（幂等，沙箱挂载可达）。

**release 链缺口（待办 #5）与已补齐**：新基座 `release` 变体签的是 **debug key**（占位，属红线不碰 app/build.gradle.kts 的 signingConfigs）。→ `release-chain` 分支已补齐：`scripts/sign.sh`/`common.sh`/`verify.sh`/`purge-before-push.sh` 四件套自 c170c5eb 原样移植（安全逻辑一行未动）+ `.github/workflows/release.yml`（push tag `v*` → 4 Secret 预检 fail-fast → 密钥库解码到 `$RUNNER_TEMP/penai-signing/` → `:app:assembleGithubRelease` → `scripts/sign.sh` 重签+指纹校验 → 附同名 Release）+ `keystore.properties.example`。**配好 4 个 Secret 后打 `v*` tag 即可试发布。** 4 个 Secret 名见 `scripts/README.md`（build 一个都不需要）。

**文档**：仓库改名 `Anise-Write` → **`OpenAnise-Novel`**（旧名 302 跳转）；`polish` 分支新增新基座 README 与 AGENTS.md（签名红线/工程铁律/基座边界）。

### 旧仓库（ZorvAI 线）状态——**冻结，不再修**

- HEAD = `c170c5e`，CI 失败根因已定位：Phase 9 裁剪误删 `QuroChatViewModel` 134 行 + `jsonToMap` 丢失 + `QuroTool.kt` 返回值没改完。
- **迁移路线下该 bug 作废**（旧代码不进新基座），不再修、不再推。

---

## ✅ 旧线已完成（全部 10 阶段，供参考）

| 阶段 | 内容 | 证据 |
|------|------|------|
| Phase 0-8 | 环境/AI闭环/工具域44个/技能流派/子代理/基座修复/关系图v2/审查精修 | ✅ `f113092` 绿 |
| Phase 9 | 裁剪与包体优化（集群/MCP/bot/ACI/CMS/插件/KaleidoBox 等） | ✅ `9a74d0b`（迁移线作废） |
| P1-4 | 记忆双轨（十节快照+五表图谱+RRF K=60） | ✅ `f113092` |

**已取消**：⑧ 富文本编辑器（2026-10-23 用户决策）。

---

## 🚫 明确不做

- 富文本编辑器（WebView 富文本）
- 小说项目 CLI 辅助工具（`novel_cli.py` 已写于 `/var/minis/workspace/novel-tools/`，但那是小说项目辅助，**不是软件迁移**，不再继续）
- 旧 ZorvAI 仓库的 CI 修复

---

## 🔧 AI 工作约定（避免重复踩坑）

1. 本地**不能编译**，CI 是唯一编译器；本地改动只能静态自检；
2. 改大文件一律 python 精确替换脚本 + `count==1` 断言；
3. Kotlin 注释避免 `/` 紧跟 `*`（嵌套块注释杀手）；
4. `github.com` 直连时断时续 → 走 `api.github.com` / `codeload.github.com`；
5. `/var/minis/mounts/**` 多只读，写文件放 `/var/minis/workspace/**`；
6. **不写会话记忆**（用户已关闭）；进度只落 PROGRESS.md；
7. 提交规范 `[Phase N] 模块: 描述`；`feature/penai` 与 `main` 始终同步推。

### 🧭 会话交接与平台机制备忘（2026-11-07 22:50）

- **上下文压缩（已更正早前误判）**：平台自带 `dsh-compaction-basic`（**自动**：逼近模型上下文上限即把最旧历史压成摘要；上下文溢出报错后先压再重试）+ `dsh-command-compact`（聊天输入 `/compact` **手动**压，报告压缩条数与省下的 token）。限制：压不掉系统提示词/工具/会话前缀，单条超大工具输出拆不碎。
- **跨会话记忆：平台无**（331 个 @deepseek-ai 包里没有 memory/remember 类）。状态外置 = 本文件 + 项目 AGENTS.md + 交接文件 **`/sdcard/Ai/HANDOFF-OpenAnise-Novel.md`（新会话 AI 先读它）**。
- **子代理模型分流**：App「子代理→运行限制」页 21:47 保存的 allowedModels（`custom-a/minimaxai/minimax-m3.1-flash`、`custom-a/z-ai/glm-5.3-flash`）**只在新会话创建时写入**；该时刻之后的会话可用 subagent 工具显式分流模型；`spawn_teammate` 不带模型参数，成员只能继承父路由。
- **CI 第 5 轮**：`fix-compile@a53b065` = Kotlin 2.1.0→2.1.20 + KSP 2.1.20-1.0.31（KSP1 线，Room 2.6.1 无碍），修上游 SpeechOffloadHandler.providerFromMic 的 K2 后段崩溃（`when(val capture=...)` 智能转换；上游无 CI 从未触发）。
- **CI 第 6 轮**（11-08 凌晨）：`af85ff2` = gradle.properties 内存三件套（Gradle jvm -Xmx3g + MaxMetaspace 1g、Kotlin daemon -Xmx3g、workers 2；原堆仅 2g 是 OOM 根因）→ **`:app:assembleDebug` 首次全绿（42 tasks，编译链通过）**；挂在 build.yml 引用不存在的 `testStoreDebugUnitTest`（上游 `beforeVariants` 禁用 store 非 release 变体，task 不生成）。
- **CI 第 7 轮**：`eb381bf` = build.yml 删掉不存在的 testStoreDebugUnitTest → 挂**上游测试源码编译**：`app/src/test` 的 `com/openminis/app` 包在 Kotlin 2.1.20 下 9 错 5 文件（`similar`/`keySet` unresolved + internal 可见性暴露；上游无 CI 从未暴露），测试适配另立任务。
- **CI 第 8 轮**：`585fc4a` = build.yml 注释单测步骤（先保 assembleDebug 主链绿，测试适配后恢复），跑中。
- **writing 块集成（11-08）**：run #95 红（NovelReviewTools.kt:420 companion 误用于 standalone object）→ 常量提升修复 → **run #96 绿**。novel_review/novel_polish 已注册进 AgentTools + ChatViewModel（Git Data API 走通 1.17MB 大文件）。
- **数据层+memory 集成（11-08）**：查明「17 数据层文件」从未进过远端（只在沙箱工作树）；用户确认 = ref-old c170c5eb 原版 → run #113 **绿**：落地数据层 9 文件（NovelModels/Repository/asset×2/GraphStore/NovelMemoryStore/**NovelAnalyzer 一致性主体**/workflow×2）+ memory 6 文件 + novel_memory_text/link/graph 三工具注册，6 工具 add 各 1 次复核无重复。
- **半成品静态审查完成（11-08 凌晨）**：memory 6 文件 + writing 3 文件全部通过静态审查，逐文件结论在 `/tmp/port/REPORT.md`；9 文件已按新树相对路径放 `/tmp/port/ready/`（唯一编译炸点 NovelMemoryGraphTools.kt:15 错包名 import 已修）；注册点已定位：AgentTools.kt:59 后加 5 个 add、ChatViewModel.kt:64 后加 5 个 import、:14153 后加 5 个 when 分支。writing 块无前置依赖可先集成；memory 块依赖 17 已完成文件（GraphStore/NovelMemoryStore 必须在树）。
- **待集成半成品**：`/tmp/port/memory`（6 文件 1342 行：记忆双轨+RRF+图谱）、`/tmp/port/writing`（3 文件 1002 行：审读/润色/去AI味）；`/tmp/port/skills`、`/tmp/port/graph-ui` 为空。
- **剩余 2 块缺口**：关系图 v2 界面（数据层 GraphStore 已在树，Canvas/交互层未移植）、25 流派+6 子代理技能包（旧线 assets/skills 109 资产在 ref-old，需适配 Minis SKILL.md 机制）。一致性检查/记忆检索/润色/报告类四块已落地（run #96、#113 绿）。

### ✅ 四分支合并完成（2026-11-08 09:00–09:30 · 服务端 merge API）

| 步 | 合并 | 结果 | CI |
|---|---|---|---|
| 1 | `polish` → `fix-compile` | `5a7cc40` 零冲突 | 绿 |
| 2 | `release-chain` → `fix-compile` | `1dfdbe0` 零冲突 | 绿 |
| 3 | `ci-setup` → `fix-compile` | `33ec3f4` 唯一真冲突 = `build.yml`（add/add），以 fix-compile 实测版为准；其余 58 文件两侧 blob sha 一致 | 绿 |
| 4 | `fix-compile` → `minis-migration` | `a99c5e5` fast-forward | 绿 |
| 5 | `minis-migration` → `main` | `64d45a6` **main 由文档态转完整态** | 绿 |

- **main 合并处置**：基底 = minis-migration 完整树（2279 blob）；main 独有文档资产全部保留（PROGRESS/PROJECT_RECORD/README.en/LICENSE/NOTICE/PERMISSIONS/ENGINEERING_CONVENTIONS + docs/** 设计书与计划书）；`.gitignore` 取 main 完整版（保留 `*.jks/*.keystore/*.p12/keystore.properties` 全部密钥忽略）并补入 minis 侧 `app/libs/rclone.aar`；`AGENTS.md` 取新基座版（DSH 实际加载规则）；`README.md` 取 main 完整版与 README.en.md 配套。
- **环境重建完成（重装后）**：`/root/.dsh/github-token`(600) + `~/.git-credentials`(store helper) + `/usr/local/bin/ghtok`（读 token 不回显）+ `/usr/local/bin/gitm`（ghproxy 镜像，只读加速）。
- **本机网络结论**：`api.github.com` / `codeload.github.com` / `registry.npmmirror.com` 通；**`github.com` 的 git HTTPS(443) 被阻断**（TLS 非正常终止），ghproxy 镜像 clone/fetch 亦失败（partial clone 不支持 + 连接重置）→ 所有读写走 **API**（merges / Git Data / Contents），本地 clone 用 codeload tarball。
- **技能包移植方案已出**：[SKILL_PORTING_PLAN_2026-11-08.md](./SKILL_PORTING_PLAN_2026-11-08.md)（37 文件清点、新旧机制 6 项差异、B0–B5 分批约 9 人天、R1–R9 风险）。**下一步需用户先决策 D1–D6**（流派 ASCII id 方案、默认开关、6 子代理形态、规约强制力补偿、persona 归属等）。

### 🔨 关系图 v2 UI 开工（2026-11-08 14:30–15:10 · 分支 `graph-v2-ui`，commit `a30fa2e`）

> **用户定调（13:39）**：「关系图必须 minis 持平，不用旧 ui 方案」——即严格执行
> [OpenAnise-Novel_UI_SPEC.md §0](./design/OpenAnise-Novel_UI_SPEC.md)「完全沿用 Minis 界面布局」，
> 旧线 `ui/novel` 5 文件只作数据契约参考，视觉与交互按 §5.8 / §8.5 重写。

| 文件 | 作用 |
|---|---|
| `ui/novel/NovelDesign.kt` | 设计令牌单一真相源：颜色走 MaterialTheme 的 iOS 分组表面（page/card/outline）、节奏/字阶对齐 `design_tokens.json`；关系图专属令牌（节点直径 56dp、强度 1-5→边宽 1-4dp、邻边高亮 alpha、6dp 光晕）集中一处，Composable 禁裸 dp |
| `ui/novel/GraphLayoutEngine.kt` | 纯 Kotlin 斥力物理（Fruchterman-Reingold 变体：全对斥力 + 边引力 + 弱向心 + 阻尼 + 固定迭代上限），零 Compose 依赖可单测；数据层人物名为天然主键故节点 id 即人名 |
| `ui/novel/RelationshipGraphCanvas.kt` | Canvas 绘制：节点 = cardSurface 圆 + 1dp outline 描边 + 角色色外圈；边类别色 + 60% 不透明度，选中节点邻边升 100% + 6dp 模糊光晕；拖拽平移、双指缩放 0.4–3x、点选高亮；绘制块不读 Composable 状态（§0.3） |
| `ui/novel/NovelRelationshipGraphScreen.kt` | 两级结构：作品列表（复用 `SettingsSection`/`SettingsRow`，不发明新视觉语言）→ 力导向画布 + 底部详情面板；数据 = `GraphStore.listRelationships(workId)`，节点取关系端点人名并集，边按 (from,to) 去重 |
| `res/values[-zh]/strings_novel_graph.xml` | 12 条中英双语资源 |
| `SettingsScreen.kt` / `AppNavigation.kt` | 入口：设置 › Agent Runtime 组末新增「关系图」行（图标 `Icons.Outlined.GraphicEq`，仓中有先例）→ `Routes.NOVEL_GRAPH` |

**落地方式**：Git Data API 建 blob→base_tree 增量 tree→commit→update ref（本机 git 443 不通，见上文网络结论）。

**CI 第 1 轮失败 → 已修（`a30fa2e` 红 → `1af6dbc`）**，三条教训：
1. **静态「未使用 import」检测会误判委托**：`var x by remember` 的属性委托语法在源码里不出现 `getValue`/`setValue` 字面量，但编译期必须有 `androidx.compose.runtime.getValue/setValue` 两个 import。静态扫描后必须**按 `by remember` 出现次数反查**，不能按字面量判断。
2. **优先用本仓有先例的 API 面**：`DrawScope.drawText(textLayoutResult = …)` 全仓无先例、签名跨版本有变动，改走「标签在布局层」（`Box` + `Modifier.offset` + `Text`），Canvas 只画线/圆。**本地不能编译时，先例 = 编译保险**。
3. **分支名必须在 workflow 触发名单内**：`build.yml` 的 `on.push.branches = [minis-migration, main, feature/**, ci-setup, fix-compile]`，平级分支名 `graph-v2-ui` 不触发任何 CI（静默无 run，不是绿）。已改名为 `feature/graph-v2-ui`。

**分支命名约定（新增铁律候选）**：新工作分支一律 `feature/<name>`，否则 CI 不跑、误以为已验。

## 📚 小说写作域收尾归档（2026-12-04 · 分支 `feature/novel-workspace`）

> **状态：功能暂停，先归档，不再改功能代码。** 本轮只更新本文件。
> 数据仍走 `core/novel` 的 `NovelRepository` 结构化模型与 `filesDir/novel/**`，未新建第二套存储。

### 三个页面

| 页面 | 文件 | 说明 |
|---|---|---|
| 作品列表（小说工作台一级） | `app/src/main/java/com/ai/assistance/quro/ui/novel/NovelWorksScreen.kt` | 作品卡片、卷/章/总字数摘要；新建作品、空态、加载态、写入失败提示 |
| 章节目录（作品 → 卷 → 章节） | `app/src/main/java/com/ai/assistance/quro/ui/novel/NovelChapterCatalogScreen.kt` | 按卷分组；显示 `unwritten/draft/polishing/completed` 四态与字数；新建卷/章节；作品不存在 / 无卷 / 卷内无章节三类空态 |
| 正文阅读/编辑 | `app/src/main/java/com/ai/assistance/quro/ui/novel/NovelChapterEditorScreen.kt` | 可编辑正文、实时字数、字号/行距、停笔 1.2s 自动保存、底栏保存状态；返回前强制保存 |
| 共用支撑 | `app/src/main/java/com/ai/assistance/quro/ui/novel/NovelUiSupport.kt` | 空态/加载态/新建对话框/章节状态文案与配色 |

### 入口与路由

| 入口 | 文件 | 说明 |
|---|---|---|
| 会话列表/工作台工具栏书籍图标 | `app/src/main/java/com/ai/assistance/quro/ui/sessions/SessionListScreen.kt` | 新增 `onNovelWorkspaceClick`，进入 `Routes.NOVEL_WORKS` |
| 设置页「小说写作」行 | `app/src/main/java/com/ai/assistance/quro/ui/settings/SettingsScreen.kt` | 与既有「关系图」行并列，同属写作域 |
| 导航接线 | `app/src/main/java/com/ai/assistance/quro/ui/navigation/AppNavigation.kt`、`.../ChatSplitScaffold.kt` | `NOVEL_WORKS` / `NOVEL_CHAPTERS` / `NOVEL_EDITOR` 三级路由，参数 URI 编解码 |
| 中英文案 | `app/src/main/res/values/strings_novel_workspace.xml`、`app/src/main/res/values-zh/strings_novel_workspace.xml` | 其余语言包暂回退英文 |

### 分支与提交

- 分支：`feature/novel-workspace`（基于 `origin/main` `fb7b112`；`feature/**` 才触发 CI）
- 功能 HEAD：`302c38efd6e9d32ec8cdeca5cb75699588eed891`（本归档文档提交在其后）

| 提交 | 内容 |
|---|---|
| `19488a1` | 三个页面、共用支撑、入口与路由、双语文案 |
| `fb7f3e2` | 摘取 main 上 4 个 `[T-test-baseline]` 提交（`47ca167`/`bfa66df`/`c1b647a`/`851b2f3`）的测试基线修复；**不含** runtime S0，未 rebase、未合并 main |
| `302c38e` | 首页新增小说入口后，`BadgedIconButtonTest` 工具栏按钮计数 2 → 3 |

### CI

- Run：`47275045526` — **success**
- 链接：https://github.com/vx1375828505/OpenAnise-Novel/actions/runs/47275045526
- `构建 Debug APK（github + store）` 与 `单元测试（github 风味）` 均通过（约 13.5 分钟）。

### 遗留问题与风险（未处理）

1. **尚未合入 main**：等用户单独确认；当前 main 仍在陆续合入运行时分支。
2. **与运行时分支合并时可能重复测试基线提交**：本分支把 main 的 `47ca167`/`bfa66df`/`c1b647a`/`851b2f3` 压成了一个 `fb7f3e2`。合并时 main 侧存在同内容原提交，容易产生重复/冲突；建议合并时**以 main 的原提交为准并丢弃 `fb7f3e2`**。已验证 `fb7f3e2` 与 `c80c87e..851b2f3`（排除 `PROGRESS.md`）的 diff 哈希完全一致。
3. **界面面板与 topic 绑定还未接**：小说入口目前是独立路由，尚未与聊天 topic/会话绑定；没有「某 topic → 某作品/章节」的上下文传递，也没有从 topic 打开小说面板的深层入口。
4. **本地仅主题/中文文案**：其余语言包回退英文；若产品要求全量本地化，需补 21 个语言包。
5. **阅读偏好不跨端同步**：字号/行距只存本机 `SharedPreferences`（`novel_editor_prefs`），属于阅读偏好，未进小说数据层。
6. **编辑能力边界**：只有新建作品（默认第一卷）/卷/章节；没有重命名、删除、拖拽排序、手动改章节状态。状态主要由写入正文自动从 `unwritten` 变 `draft`，其余状态需工具/数据侧写入。
7. **自动保存窗口**：进程被杀可能丢失最后约 1.2s 输入；返回会强制保存，但外部强杀不覆盖。
8. **无页面级 UI 测试**：三个新页面没有 Compose UI 测试；单测只覆盖了工具栏按钮计数。
9. **测试基线改动含生产代码**：`fb7f3e2` 还包含 `ClaudeOAuthManager.kt` / `AnthropicProvider.kt` 的 OAuth 路径修复，与运行时分支合并时可能冲突。
10. **未本地编译**：一切以远程 CI 为准；本次 CI 绿只证明当前提交可编译、单测通过。
11. **超长章节未压测**：编辑器为 `BasicTextField + verticalScroll`，超长正文的性能/内存表现未验证。
12. **工作区位置**：开发在 linked worktree `/home/trae/worktrees/novel-workspace`；`/workspace/OpenAnise-Novel` 还有其它运行时分支的未提交改动，未触碰。

### 下一步（待用户确认）

- 先决定是否合并 `feature/novel-workspace` 到 main（合并时按第 2 条处理 `fb7f3e2`）。
- 再接「界面面板 ↔ topic 绑定」；随后补重命名/删除/排序、章节状态编辑、全量语言包与页面级 UI 测试。

*最后更新：2026-12-04 · 小说写作域三个页面与入口已归档到 `feature/novel-workspace`（`302c38e`），CI run `47275045526` 绿；未合 main，等用户确认*
