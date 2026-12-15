pluginManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") } // [T-release-429] Central 回 429 时兜底
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // [T-robolectric-offline] Robolectric's Android jars (80–200 MB each)
        // come only from Google's Central mirror: Gradle moves on to the next
        // repository on a 404 but NOT on a 429, so a rate-limited Central fails
        // the build outright (PR #40, 2026-12-15) instead of falling back.
        exclusiveContent {
            forRepository { maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") } }
            filter { includeModule("org.robolectric", "android-all-instrumented") }
        }
        google()
        mavenCentral()
        // [T-release-429] Maven Central 偶尔对 GitHub 编译机回 429（太多请求），
        // v1.17 发版就因此失败。Central 一出错 Gradle 会接着问下一个仓库，
        // 这里放 Google 官方的 Maven Central 镜像兜底（内容和 Central 一模一样）。
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        // [T-android-vad] RealTimeCutVADLibraryForAndroid ships via JitPack
        // only. Same author and same underlying stack (Silero + ONNX Runtime +
        // WebRTC APM) as the RealTimeCutVADLibrary SPM package iOS already
        // uses, so both platforms segment speech with the same model and the
        // same tunables.
        maven { url = uri("https://jitpack.io") }
        // rclone.aar — the backup feature's remote destinations (SMB / WebDAV /
        // SFTP / S3 / FTP). Not published to any Maven repo: it is built from
        // deps/rclone-mobile by `deps/build_rclone_android.sh`, which is also
        // what produces the iOS XCFramework from the same Go sources and the
        // same trimmed backend list. Treated as a build artifact, not a vendored
        // binary — see docs/backup-restore-design.md §6.2.
        flatDir { dirs("app/libs") }
    }
}

rootProject.name = "OAN"
include(":app")
