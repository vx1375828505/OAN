<div align="center">

<img src="docs/images/banner.svg" alt="OAN: an AI novel-writing app for your phone" width="100%">

### OAN (full name: OpenAnise-Novel)

**One AI "supervisor" leading a small team of writers, helping you get a long novel written, kept consistent, and finished.**

You just say what you want. It splits the work, hands it out, checks it and reports back to you. Bad edits can be rolled back, and the AI can't touch your manuscript without permission.

[⬇️ Free download](https://github.com/vx1375828505/OAN/releases/latest) · [What it does](#what-it-does) · [Get started in three steps](#get-started-in-three-steps) · [FAQ](#faq) · [Change log (Chinese)](./PROGRESS.md) · [中文](./README.md)

> **🧑‍💼 One supervisor, one team**: no more one chat window trying to carry a million-word book
> **📂 Your manuscript is always plain files**: kept in a folder you choose, safe even if you uninstall
> **↩️ Undo a bad edit in one tap**: the old version is saved before the body text is changed
> **🖋 25 web-novel genres**: urban, xuanhuan, mystery, period drama and more, applied with one sentence

[![Latest release](https://img.shields.io/github/v/release/vx1375828505/OAN?label=release&color=B5402E)](https://github.com/vx1375828505/OAN/releases/latest)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84.svg)](#download-and-install)
[![License GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-8A8A8A.svg)](./LICENSE)

</div>

---

> The app's interface and its built-in writing guides are in Chinese, and it is made for Chinese web novels.

## What this is

For a long web novel, one AI chat window is often not enough. After a while it forgets the setting, a bad rewrite can't be undone, and after every chapter you still have to check for contradictions yourself. This app works differently:

- **One supervisor, a few helpers.** You only tell the AI in the main chat (the supervisor) what you want. The supervisor splits the work and hands it to six kinds of helpers, called sub agents below: outline, characters, foreshadowing, polishing, review and consistency checking. When they finish, the supervisor collects the results and reports to you.
- **A book is a normal folder.** Each book lives in a phone folder you pick, as plain `.md` / `.txt` files you can also open and edit on a computer.
- **Bad edits can be undone, and the AI can't change things on its own.** The old body text is saved before every overwrite. Sub agents can only read by default, and they only get tools the supervisor names.

> The app is free and open source. The writing AI comes from the model service you set up yourself, at that provider's prices, so it needs an internet connection.

## Screenshots

| You only talk to the supervisor | A book is a normal folder |
|:---:|:---:|
| <img src="docs/images/screen-chat.svg" alt="Supervisor chat: splitting, handing out and checking work" width="100%"> | <img src="docs/images/screen-shelf.svg" alt="Bookshelf: a book is a folder" width="100%"> |

| One card per task, visible from start to end | Edits can be undone, saving stamps a seal |
|:---:|:---:|
| <img src="docs/images/screen-board.svg" alt="Collaboration feed: every step on record" width="100%"> | <img src="docs/images/screen-editor.svg" alt="Editor: vermilion seal and version history" width="100%"> |

<p align="center"><sub>These are mock-ups of the interface (vermilion red, rice-paper texture). Real phone screenshots will replace them after release.</sub></p>

## Download and install

1. Open the [releases page](https://github.com/vx1375828505/OAN/releases/latest) and download `OAN-<version>.apk` (for example `OAN-v1.17.apk`, the official build, about 40 MB; v1.16 and earlier were named `app-signed.apk`).
2. Open the file on your phone to install it. The first time, Android asks whether to allow apps from unknown sources: allow it.
3. Your phone needs **Android 8.0 or newer**.

<details>
<summary><b>Want the newest features first? Get a test build</b></summary>

Features marked 🆕 below were added on 9 to 11 December 2026 and are not in the official release yet. To use them, install a test build:

1. Sign in to GitHub and open this repository's [Actions page](https://github.com/vx1375828505/OAN/actions/workflows/build.yml), where the app is built in the cloud.
2. Open the latest run with a green ✅, scroll to **Artifacts** at the bottom, and download `oan-debug-apk` (a zip file; unzip it to get the installer).
3. Test builds are kept for 30 days. They are signed differently from the official build, so you may need to uninstall the official one first. Your books are in a folder you chose, so uninstalling the app does not delete them.

</details>

## Get started in three steps

1. **Add an AI service**: Settings → "AI providers" → Add, then enter the model's API address and key. OpenAI, Claude and Gemini formats are supported, and so are relay services.
2. **Create a book**: Works → New work. The first time, you pick a folder on your phone. The book goes there, and the app lays out the folders for a new book (see "New book layout" below).
3. **Start writing**: Open a chat, bind it to the book, and say "write chapter one for me". If you want the AI to strictly hand out work and never write itself, turn on "Supervisor mode" in the chat's skills.

## What it does

### 🧑‍💼 A supervisor leading helpers

- **Six kinds of sub agents**: outline, characters, foreshadowing, polishing, review and consistency checking. A fixed role table says what each one reads and delivers, and the supervisor hands out work by that table.
- **Sub agents can only read by default**: to write into a folder, the supervisor has to grant that folder.
- 🆕 **Tools are off by default**: skills, external services (MCP) and the browser are all unavailable to a sub agent until the supervisor names them when handing out work. A sub agent that needs a tool halfway through can ask for it; anything that goes online is asked of you in the chat first and only granted after you agree.
- 🆕 **Supervisor mode** (off by default, turned on in the chat's skills): the supervisor only splits, hands out, checks and reports, and never writes body text. A writer sub agent drafts into `05_草稿` first, and the text moves into the manuscript only after you approve it.
- 🆕 **No getting stuck halfway**: when a sub agent's conversation is nearly full, it compresses the earlier part and keeps going.
- 🆕 **Picks up the next day**: if work was left unfinished last time, the top of the writing page reminds you, and one tap takes you back to that chat so the supervisor can continue.

### 🤝 Collaboration feed 🆕

On the home page's top bar, next to the book icon. Every task that was handed out gets a card: who is doing it, what it is, which tools it was given, and where it stands (in progress / waiting for you / stuck / done). Open a card to read the exact messages between the supervisor and the sub agent, recorded automatically. You can leave a note on a card, and the supervisor sees it the next time it replies. For a sub agent that is still working, you can add or remove its tools right on the card. Questions that need your decision don't go here; they still come up in the chat.

### 📂 New book layout 🆕

A new book starts with 13 files laid out and ready to fill in:

| File / folder | What goes in it |
|---|---|
| `00_项目铁律.md` | This book's hard rules; the AI always has them |
| `01_项目中枢/` | Project core, log, the scene card for writing a new chapter, story memory (current volume, character status, timeline, foreshadowing table) |
| `02_核心资料库/` | World setting, full outline, volume outlines |
| `03_正文/` | The manuscript, starting from "第001章：开篇" |
| `04_人物卡/` | Character card template |
| `05_草稿/` | AI drafts land here first |
| `07_参考资料/` | Reference material you collect |
| `99_历史归档/` | Old things you no longer use are moved here instead of deleted |

Books with older folder names are still recognised; you don't need to rename anything.

### ✍️ Writing helpers

- 🆕 **Undo edits**: before the AI overwrites body text, and before your first save in the editor, the old version is copied into `改稿前/` inside the drafts folder. Editor ⋯ → "Version history", tap an entry to roll back. If something else (such as the AI) changed the chapter and you then save in the editor, you are warned first.
- 🆕 **The book's rules are always included**: the book's `00_项目铁律.md` is sent to the AI automatically (up to 4,000 characters), sub agents included, so you don't have to repeat it.
- 🆕 **Shortcuts**: type `/` in the input box for "write the next chapter, remove the AI tone, review this chapter, update memory". You can add your own in the book's `快捷指令/` folder (file name = command name, content = what to say).
- 🆕 **Automatic check after writing**: each time the AI writes a chapter in, a short check is attached: change in length, AI tone, whether the chapter ends on a hook, and banned words (only when the book has `禁词表.txt`). It only points things out and never edits.
- 🆕 **Writing packs**: Works ⋯ → "Writing packs" offers five genre packs (mystery, xuanhuan, female-oriented romance, urban, period). One tap installs the matching genre skills and shortcuts; on removal, files you never changed move to the history archive.
- **25 web-novel genres**: urban, xuanhuan, mystery, period, romance, rule horror, honghuang, cultivation and more. Each is a set of writing notes you can apply to the current book. There is also a set of Tomato writing-course notes (off by default).
- **A fixed workflow for one chapter**: understand the request → gather material → detailed outline → draft → self-review → polish → deliver. Every step is saved, so you can stop and pick up later.
- **Character relationship graph / foreshadowing table**: relationships between characters are drawn as a graph, and tapping one person highlights theirs; foreshadowing can be tracked across the whole book from setup to payoff.

### 🖌 Vermilion interface 🆕

The novel pages' main colour changed from blue to vermilion red, with a few small animations: book titles appear character by character like ink spreading, books on the shelf rise in one after another, opening a book zooms its contents page out from the middle, a successful save in the editor stamps a small vermilion "存" seal, and results in the collaboration feed type out character by character. The chat and settings pages are unchanged.

### 🔒 Safety

- 🆕 When the AI reads or writes files it can't leave the book's folder, and it can't read the app's own settings (which hold your keys).
- 🆕 Saving happens in one step: an error halfway through never leaves half a chapter behind.
- 🆕 If an AI service address is mistakenly written as unencrypted `http://`, requests that carry a key are stopped before they leave, with a prompt to switch to `https://`. Home network addresses (for example a local model on your computer later) still work.
- 🆕 A link on a web page can't secretly run commands in the app's terminal.

## FAQ

**Does it cost money?** The app is free. AI usage is billed by the model provider you set up.

**Where are my books stored? Can they get lost?** In a phone folder you chose, as normal files. Uninstalling the app does not delete them. Copying the whole folder to a computer or cloud drive now and then is a good idea.

**Does it work offline?** Writing calls the AI, so it needs a connection. Reading and editing your book does not.

**Can I use it on a computer?** There is only an Android version for now. Your books are normal files, so you can read and edit them on a computer.

---

## For developers

> 📌 **AI agents taking over, or anyone checking progress: read [PROGRESS.md](./PROGRESS.md) first** (the single progress log, in Chinese, so you don't need to scan the whole repo). The overall project record is [PROJECT_RECORD.md](PROJECT_RECORD.md).

This project is built on **[OpenMinis](https://github.com/OpenMinis/OpenMinis)** (an Android AI agent base, GPL-3.0), in Kotlin and Jetpack Compose. The base provides the terminal, script engine, tool runtime, plugins, memory and the general chat UI; this project adds the novel workflow, tools, skills, sub agents and writing UI. It was code-named PenAi, renamed Anise Write on 2026-10-22, took its current full name on 2026-11-07, and switched the repo and docs to the short name OAN on 2026-12-11 (the Android package name never changed, so updates install over older versions).

<details>
<summary><b>Repository map</b></summary>

| Path | Contents |
|---|---|
| `app/src/main/java/com/ai/assistance/quro/core/novel/` | Novel data and rules: works / volumes / chapters, materials, graphs, chapter workflow, new-book template, writing packs (plain Kotlin, unit-testable) |
| `app/src/main/java/com/ai/assistance/quro/tools/` | Novel tools (`novel_write` / `novel_review` / `novel_polish` / memory and graph tools, etc.) and their registration |
| `app/src/main/java/com/ai/assistance/quro/ui/novel/` | Writing UI, collaboration feed, relationship graph; `NovelDesign` holds colours and sizes |
| `app/src/main/assets/skills-novel/` | Built-in skills: 25 genres, `novel-writing` (with the sub-agent role table), `novel-supervisor` (supervisor mode), `tomato-craft` |
| `app/src/main/assets/novel-preset/` | The new-book template shipped with the app |
| `docs/plan-v1.1/` | The OAN refactor plan (Chinese) |
| `docs/design/` | UI design spec, model group spec |
| `docs/progress/` | Phase notes, handoff documents, on-device acceptance checklist |

</details>

<details>
<summary><b>Build from source</b></summary>

### Requirements

- An **Android 8.0+ (API 26+)** device
- **Dev machine**: JDK **17+**, Android SDK (compileSdk 36 / minSdk 26), the **NDK** (for cross-compiling rclone with gomobile), **Go 1.25+** and `gomobile` (to produce `rclone.aar`)

### Build

> ⚠️ **Build `rclone.aar` before the first build.** Backup depends on it, and it is a build product that is not committed (Gradle reads it from `app/libs/` via `flatDir`). Without this step `:app:assembleDebug` fails because the `rclone` dependency is missing.

```bash
# 1. Clone
git clone https://github.com/vx1375828505/OAN
cd OAN

# 2. Prepare the environment
#    - Install JDK 17+, put sdk.dir=/path/to/Android/Sdk in local.properties
#    - Install the NDK and make sure Go 1.25+ is on PATH

# 3. Produce rclone.aar (the same script CI uses)
go install golang.org/x/mobile/cmd/gomobile@latest
gomobile init
export ANDROID_NDK_HOME=/path/to/Android/Sdk/ndk/<version>
deps/build_rclone_android.sh          # writes deps/build/rclone/rclone.aar
cp deps/build/rclone/rclone.aar app/libs/

# 4. Debug build (github + store flavours, one APK each)
./gradlew assembleDebug
#    Output: app/build/outputs/apk/{github,store}/debug/app-*-debug.apk

# 5. Release build (bring your own signing config, credentials aligned with scripts/sign.sh)
./gradlew :app:assembleGithubRelease
#    Output: app/build/outputs/apk/github/release/app-github-release.apk

# Clean
./gradlew clean
```

> There are only two flavours: `github` (`isDefault`, with update checks and in-app install) and `store` (no update checks); they differ in `BuildConfig.SELF_UPDATE` / `AUTO_UPDATE_CHECK` / `IN_APP_INSTALL`. Official releases go through `scripts/sign.sh` (idempotent verify / re-sign) and the tag-triggered release workflow.

### Cloud builds (CI)

The `build` workflow runs on every push to `main`, `feature/**` and a few other branches: debug builds (github + store) → unit tests → upload the APKs (Artifacts, kept 30 days). A `v*` tag triggers a signed release, attached to the [releases page](https://github.com/vx1375828505/OAN/releases). Project convention: nothing is built locally; CI is the only judge of compiling and tests.

</details>

<details>
<summary><b>Document index</b></summary>

| Document | Contents |
|---|---|
| [`docs/plan-v1.1/plan.md`](docs/plan-v1.1/plan.md) | The OAN refactor plan: target shape, capability trim list, UI route (Chinese) |
| [`docs/design/OpenAnise-Novel_UI_SPEC.md`](docs/design/OpenAnise-Novel_UI_SPEC.md) | Mobile UI design spec |
| [`docs/design/ModelGroup_SPEC.md`](docs/design/ModelGroup_SPEC.md) | Model group / writing tier spec (choosing a model per task) |
| [`docs/progress/ACCEPTANCE_CHECKLIST.md`](docs/progress/ACCEPTANCE_CHECKLIST.md) | On-device acceptance checklist |

</details>

## License and attribution

- OAN is a derivative work of **OpenMinis** (GPL-3.0): the base code comes from OpenMinis, and the project as a whole is released under **GPL-3.0** (see [`LICENSE`](./LICENSE)).
- **ZorvAI** (Apache-2.0) was this project's base before 2026-11-07. Because it is Apache-2.0 licensed, **all of its copyright and attribution notices are kept** in the move to GPL-3.0; see the first section of [`NOTICE`](./NOTICE).
- **NOTICE** keeps the full attribution list for the upstreams (OpenMinis / ZorvAI) and every third-party component (GeckoView / MIT / Apache-2.0, etc.). GPL-3.0 does not exclude third-party components under other licences as long as their own licences allow redistribution, and their notices are kept as they are.
- The interface's **visual pattern** follows OpenMinis's iOS implementation (`src/ios/`): **only layout and values** are taken (grouped lists, inset dividers, desaturated iOS blue, coloured rounded icons). The implementation is written independently and **copies none of its code or assets**; the values live in `NovelDesign` (`design_tokens.json` is the source of truth). A visual pattern is not a "derivative" in the GPL-3.0 sense, but releasing under the GPL is the safer choice, so the licence is not split.
- Domain assets draw on **novelIDE** (MIT): only its **information architecture and interaction patterns** are referenced, and **none of its Flutter code was ported**. If code is ever brought in, its MIT copyright notice must be kept.

## Contributing

Issues and PRs are welcome. Please don't commit build products or prebuilt native libraries (for either flavour), don't commit signing credentials (`keystore.properties` / `*.jks` / `*.p12` are never committed), and write commit messages as `[T-xxx] module: description`.

## Keywords

web novel writing AI · AI novel writer · Android AI agent · write novels on your phone · chapter workflow · character relationship graph · foreshadowing tracker · Chinese web fiction · Jetpack Compose · LLM writing
