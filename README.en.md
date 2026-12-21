<div align="center">

[简体中文](./README.md) · **English**

<img src="docs/images/banner.svg" alt="OAO (Open Arc Office): an AI long-form novel writing app for Android" width="100%">

# OAO

**Open Arc Office · An AI writing workbench for long-form web novels on Android**

One AI "supervisor" leads a team of sub-agent writers: it splits the work, hands it out, checks it and reports back.<br>
Your manuscript stays as plain files in your own folder, and every change is versioned so it can be rolled back.

[![Latest release](https://img.shields.io/github/v/release/vx1375828505/OAO?label=release&color=3B7DD8)](https://github.com/vx1375828505/OAO/releases/latest)
[![Build](https://github.com/vx1375828505/OAO/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/vx1375828505/OAO/actions/workflows/build.yml)
[![License GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-8A8A8A.svg)](./LICENSE)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84.svg?logo=android&logoColor=white)](#download-and-install)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1-7F52FF.svg?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4.svg?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)

[Download](https://github.com/vx1375828505/OAO/releases/latest) · [Features](#features) · [Quick start](#quick-start) · [Architecture](#architecture) · [Build from source](#build-from-source) · [Change log (Chinese)](./PROGRESS.md)

</div>

---

> The built-in writing skills and genre guides are written for Chinese web novels. The app interface itself is available in 22 languages.

## Contents

- [Overview](#overview)
- [Screenshots](#screenshots)
- [Features](#features)
- [Download and install](#download-and-install)
- [Quick start](#quick-start)
- [Book folder layout](#book-folder-layout)
- [Architecture](#architecture)
- [Tech stack](#tech-stack)
- [Build from source](#build-from-source)
- [Repository layout](#repository-layout)
- [FAQ](#faq)
- [Contributing](#contributing)
- [License and credits](#license-and-credits)

## Overview

A long web novel can run to hundreds of thousands or millions of characters, and a single AI chat can't carry that: it forgets the setting as the context grows, bad rewrites can't be undone, and you still have to check every chapter for contradictions. OAO organises the work differently:

| Principle | How it works |
|---|---|
| **One supervisor, one team** | You only talk to the AI in the main chat (the supervisor). Following a fixed role table, it hands work to six kinds of sub agents (outline, characters, foreshadowing, polishing, review, consistency), then checks the results and reports to you. |
| **A book is a folder** | Each book lives in a phone folder you choose, as plain `.md` / `.txt` files that you can also open and edit on a computer. Uninstalling the app does not delete them. |
| **Least privilege by default** | Sub agents are read-only by default. Each writable folder and each tool must be granted by the supervisor, and anything that goes online needs your approval first. |
| **Every change is traceable** | Before the AI overwrites body text, and before your first save, the old version is kept automatically. Any change can be rolled back from Version history. |

> The app is free and open source. The language models come from a provider you configure, billed at that provider's prices, so writing needs an internet connection.

## Screenshots

| Talking to the supervisor | Bookshelf |
|:---:|:---:|
| <img src="docs/images/screen-chat.svg" alt="Supervisor chat: splitting, handing out and checking work" width="100%"> | <img src="docs/images/screen-shelf.svg" alt="Bookshelf: each book is a folder" width="100%"> |

| Collaboration feed | Chapter editor |
|:---:|:---:|
| <img src="docs/images/screen-board.svg" alt="Collaboration feed: one frosted-glass card per task" width="100%"> | <img src="docs/images/screen-editor.svg" alt="Editor: version history and save indicator" width="100%"> |

<p align="center"><sub>These are frosted-glass interface mock-ups (not real device screenshots). Real device screenshots are still to come.</sub></p>

## Features

### Multi-agent writing

- **Six kinds of sub agents**: outline, characters, foreshadowing, polishing, review and consistency checking. A built-in role table defines what each one reads and delivers, and the supervisor assigns work by it.
- **Supervisor mode** (a chat skill, off by default): the supervisor only plans, assigns, checks and reports, and never writes body text itself. A writer sub agent drafts into `05_草稿/` first, and the text moves into the manuscript only after you confirm.
- **Acceptance criteria**: a task can carry up to six criteria, and the sub agent states for each one whether it was met.
- **Tools granted on demand**: skills, MCP and the browser are off for sub agents until the supervisor names them. A sub agent can ask for more mid-task; requests that go online must be approved by you in the chat.
- **Collaboration feed**: one card per assigned task, showing who is doing it, what it is, which tools it has and its status (in progress / waiting for you / stuck / done). Open a card to read the exact messages between supervisor and sub agent, leave a note, or add and remove tools for a running sub agent.
- **Long tasks keep going**: a sub agent compresses its context automatically when it is nearly full. Unfinished work is kept across days, and the writing page offers to resume it in one tap.

### Manuscript and editing

- **Bookshelf and "continue writing"**: books sorted by most recent activity, a shortcut to the last chapter you edited, and volume, chapter and word counts.
- **Chapter editor**: words added this session, save status, a reading-progress line, next/previous chapter at the end of the text, and a live preview for font size and line spacing.
- **Focus mode**: one tap hides the top bar, bottom bar and system status bar, leaving only the text.
- **Version history**: a snapshot is taken automatically before the AI overwrites a chapter, before your first save in the editor, and before find-and-replace. You are warned before saving over a chapter that changed elsewhere.
- **Find and replace in a chapter**: live match count, highlight all matches, replace all (with a snapshot taken first).
- **Chapter reordering**: move chapters up or down in a workspace book; their version history moves with them.
- **Export the whole book**: all chapters in volume order as one `.txt`, handed to the system share sheet.
- **Character graph and foreshadowing table**: relationships drawn as a graph, with a tap highlighting one character's links; foreshadowing tracked from setup to payoff across the book.

### Writing aids

- **25 web-novel genres**: urban, xuanhuan, mystery, period drama, romance, rule horror, honghuang, cultivation and more, each a set of writing notes you can apply to the current book. Tomato writing-course notes are also included (off by default).
- **Writing packs**: five genre packs (mystery, xuanhuan, female-oriented romance, urban, period) that install matching genre skills and shortcuts in one tap; on removal, files you never changed are archived.
- **Book rules always in context**: the book's `00_项目铁律.md` is added to the system prompt automatically (up to 4,000 characters), for sub agents too.
- **Shortcuts**: type `/` for "write the next chapter", "remove the AI tone", "review this chapter" and "update memory", or add your own in the book's `快捷指令/` folder.
- **Post-write check**: after each write to the manuscript, a short report on length change, AI tone, chapter-end hook and banned words. It only reports and never edits.
- **Fixed chapter workflow**: understand the request → gather material → detailed outline → draft → self-review → polish → deliver, with every step saved so you can stop and resume.

### Model providers

- **Multiple providers**: OpenAI and OpenAI-compatible endpoints (including relays), Anthropic, Google Gemini, OpenRouter, xAI and Kimi Code.
- **Model groups and error handling**: on 429 the same model is retried first, honouring `Retry-After` or backing off 2 / 6 / 15 seconds, before switching. 401 / 403 do not trigger a blind model switch; the app tells you the key or permission is the problem. Rejected requests (400 and similar) show the provider's own message.
- **Layered prompt caching** (Anthropic API): the stable persona, tool descriptions and book rules come first and carry the cache marker; changing content goes last, reducing repeat billing.

### Interface

- **Frosted-glass theme**: translucent frosted-glass cards with angled specular edge highlights (a lightweight liquid-glass approximation) across the app, with dark and light modes. The previous rice-paper / vermilion palette code is kept in the repository for a potential future optional theme.
- **22 interface languages**: Simplified Chinese, Traditional Chinese and English, plus Japanese, Korean, German, French, Spanish, Russian, Portuguese (Brazil), Italian, Dutch, Polish, Czech, Hungarian, Romanian, Croatian, Turkish, Persian, Thai, Indonesian, Malay and Filipino. Languages other than Chinese and English are machine-translated; corrections are welcome.
- **Error log**: always on, errors only, with secrets redacted. View, copy or export it under Settings › Logs.

### Security and privacy

- AI file access is confined to the book's mounted folder: neither `..` in a path nor a symbolic link pointing outside can escape it, and the app's own settings are unreachable.
- Saves are atomic, so an error halfway through never leaves half a chapter.
- A request carrying an API key to a public `http://` address is blocked before it is sent. LAN and localhost addresses still work, for local models.
- Links on web pages can't silently run commands in the built-in terminal, and scheduled-task alarms can't be spoofed by other apps.

## Download and install

1. Download the latest APK (for example `OAO-v<version>-build<code>.apk`) from [Releases](https://github.com/vx1375828505/OAO/releases/latest).
2. Open the file on your phone. The first time, allow installing apps from unknown sources.
3. Requires **Android 8.0 (API 26) or newer**.

<details>
<summary><b>Development builds (latest from main)</b></summary>

1. Sign in to GitHub and open [Actions › build](https://github.com/vx1375828505/OAO/actions/workflows/build.yml).
2. Pick the latest successful (✅) run on `main` and download the debug APK artifact from **Artifacts** at the bottom; unzip it to get the APK.
3. Development builds are kept for 30 days and are signed differently from releases, so you may need to uninstall the release build first. Your books live in your own folder and are not affected.

</details>

## Quick start

1. **Add a model**: Settings → AI providers → Add, then enter the API address and key.
2. **Create a book**: Works → New work. The first time, pick a folder on your phone; the app creates the book's folder layout there (see below).
3. **Start writing**: open a chat, bind it to the book and say "write chapter one". For a strict division of labour, turn on Supervisor mode in the chat's skills.

## Book folder layout

A new book starts with 13 files:

| Path | Purpose |
|---|---|
| `00_项目铁律.md` | The book's hard rules, always sent to the AI |
| `01_项目中枢/` | Project core, log, scene card for a new chapter, story memory (current volume, character status, timeline, foreshadowing) |
| `02_核心资料库/` | World setting, full outline, volume outlines |
| `03_正文/` | Manuscript chapters, starting from `第001章：开篇` |
| `04_人物卡/` | Character card template |
| `05_草稿/` | AI drafts land here first; `改稿前/` holds version history |
| `07_参考资料/` | Reference material |
| `99_历史归档/` | Retired material is moved here rather than deleted |

Books using older folder names are still recognised; no migration is needed.

## Architecture

```mermaid
flowchart TB
    U["Author"] -->|requests / decisions| S["Supervisor (main chat AI)"]
    S -->|assign · grant tools and folders · acceptance criteria| A["Sub agents<br/>outline · characters · foreshadowing · polish · review · consistency"]
    A -->|deliver · request tools| S
    S -->|report / ask| U
    S & A --> T["Novel tools<br/>novel_write · novel_review · novel_polish · memory / graph"]
    T --> W[("Book workspace<br/>.md / .txt in the user's folder")]
    S & A -.->|logged| C["Collaboration feed"]
    S & A --> P["Model providers<br/>groups · backoff · caching"]
```

OAO adds a novel layer on top of the OpenMinis base:

| Layer | Responsibility | Location |
|---|---|---|
| UI | Bookshelf, catalogue, editor, collaboration feed, character graph (Jetpack Compose) | `ui/novel/` |
| Domain | Works / volumes / chapters, workspace I/O, version history, export, find, writing packs (plain Kotlin, unit-tested) | `core/novel/` |
| Tools | Novel and collaboration tools exposed to the AI | `tools/` |
| Agent runtime | Sub-agent dispatch, permission gates, compression, resumption | `agent/` |
| Models | Provider clients, group fallback, error policy, prompt caching | `provider/` |
| Base | Sandbox and terminal, MCP, built-in browser (GeckoView), scheduled tasks, backup (rclone) | OpenMinis |

## Tech stack

| Area | Choice |
|---|---|
| Language | Kotlin 2.1 |
| UI | Jetpack Compose (BOM 2025.09) · Material 3 |
| Data | Room 2.6 · kotlinx.serialization |
| Networking | OkHttp 4.12 (with SSE streaming) |
| Build | Gradle · Android Gradle Plugin 8.7 · KSP |
| Native | NDK / CMake (terminal bridge, word segmentation, crash handler) · Go + gomobile (rclone) |
| Platform | minSdk 26 · targetSdk 35 · compileSdk 36 |
| CI / release | GitHub Actions: every push and PR is compiled and unit-tested; a `v*` tag builds and publishes a signed release |

## Build from source

> This project treats **CI as the source of truth**: compilation and unit tests run on GitHub Actions ([`build.yml`](.github/workflows/build.yml)), and releases are built by [`release.yml`](.github/workflows/release.yml) when a `v*` tag is pushed. The local steps below are for reference.

**Requirements**: JDK 17+, Android SDK (compileSdk 36), NDK, Go 1.25+ and `gomobile`.

<details>
<summary><b>Local build steps</b></summary>

> Build `rclone.aar` before the first build. Backup depends on it; it is a build product that is not committed, and Gradle reads it from `app/libs/`.

```bash
git clone https://github.com/vx1375828505/OAO
cd OAO

# Produce rclone.aar (same script as CI)
go install golang.org/x/mobile/cmd/gomobile@latest
gomobile init
export ANDROID_NDK_HOME=/path/to/Android/Sdk/ndk/<version>
deps/build_rclone_android.sh
cp deps/build/rclone/rclone.aar app/libs/

# Debug APKs (github and store flavours)
./gradlew assembleDebug
# Output: app/build/outputs/apk/{github,store}/debug/

# Unit tests
./gradlew :app:testGithubDebugUnitTest

# Release APK (bring your own signing config; see keystore.properties.example and scripts/sign.sh)
./gradlew :app:assembleGithubRelease
```

Two flavours: `github` (default; self-update check and in-app install on) and `store` (self-update check off). See `BuildConfig.SELF_UPDATE` / `AUTO_UPDATE_CHECK` / `IN_APP_INSTALL`.

</details>

## Repository layout

| Path | Contents |
|---|---|
| `app/src/main/java/com/ai/assistance/quro/core/novel/` | Novel domain models and rules |
| `app/src/main/java/com/ai/assistance/quro/tools/` | Novel tools and their registration |
| `app/src/main/java/com/ai/assistance/quro/ui/novel/` | Writing UI; `NovelDesign` / `NovelTheme` hold colours and sizes |
| `app/src/main/assets/skills-novel/` | Built-in skills: 25 genres, `novel-writing` (with the sub-agent role table), `novel-supervisor` (supervisor mode), `tomato-craft` |
| `app/src/main/assets/novel-preset/` | New-book template |
| `docs/plan-v1.1/` | OAO refactor plan (formerly OAN, Chinese) |
| `docs/design/` | UI design spec, model group spec |
| `docs/progress/` | Phase notes, handoff documents, on-device acceptance checklist |
| [`PROGRESS.md`](./PROGRESS.md) | The single progress log (Chinese): requests, open issues, details of every change |
| [`PROJECT_RECORD.md`](./PROJECT_RECORD.md) | Overall project record |

## FAQ

**Does it cost anything?** The app is free. AI usage is billed by the model provider you configure.

**Where are my books stored? Can they be lost?** In a phone folder you chose, as plain files. Uninstalling the app does not delete them. Backing up the whole folder regularly is a good idea.

**Does it work offline?** Writing with the AI needs a connection; reading and manual editing do not.

**Is there a desktop version?** Android only for now. Your books are plain files, so you can read and edit them on a computer.

## Contributing

Issues and pull requests are welcome. Please read [`AGENTS.md`](./AGENTS.md) and [`ENGINEERING_CONVENTIONS.md`](./ENGINEERING_CONVENTIONS.md) first. In short:

- CI is the judge: a PR must pass the `build` check.
- Keep changes to base (OpenMinis) code minimal and mark them with a `[T-xxx]` comment.
- Don't commit build outputs, prebuilt native libraries or signing credentials (`keystore.properties`, `*.jks`, `*.p12`).
- Commit messages use `[T-xxx] module: description`; log the reason and content of every change in `PROGRESS.md`.

## License and credits

- Released under **GPL-3.0**; see [`LICENSE`](./LICENSE).
- OAO is a derivative work of **[OpenMinis](https://github.com/OpenMinis/OpenMinis)** (an Android AI agent base, GPL-3.0). The terminal, script engine, tool runtime, plugins, memory and general chat UI come from OpenMinis; this project adds the novel workflow, tools, skills, sub agents and writing UI.
- **ZorvAI** (Apache-2.0) was the project's earlier base (before 2026-11-07). Its copyright and attribution notices are kept in full in [`NOTICE`](./NOTICE).
- [`NOTICE`](./NOTICE) also keeps the attribution list for every third-party component (GeckoView, MIT / Apache-2.0 components and others).
- The UI's visual pattern follows OpenMinis' iOS implementation for layout and values only; the implementation is independent and copies none of its code or assets.
- The domain information architecture draws on **novelIDE** (MIT); none of its code is ported.
- History: code-named PenAi, renamed Anise Write on 2026-10-22, full name OpenAnise-Novel from 2026-11-07, short name OAN from 2026-12-11, and subsequently renamed **OAO (Open Arc Office)** (the Android package name is unchanged, so updates install over older versions).
