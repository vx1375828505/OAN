package com.ai.assistance.quro

import java.io.File

/**
 * Locates production Kotlin sources from a unit test so a test can add a
 * SOURCE-GREP DRIFT GUARD next to a ported decision: when the decision logic
 * is entangled in ChatViewModel (Context + DB + provider to construct), the
 * test ports the algorithm verbatim and then asserts the production file still
 * carries the load-bearing lines. If production changes without the port, the
 * guard fails instead of the port silently drifting.
 *
 * The package directory is DISCOVERED, never hard-coded: Gradle runs unit tests
 * with the module directory as the working directory, an IDE may start from the
 * repository root or a subdirectory, and the Kotlin package itself can move
 * (it did once already). [ENTRY_FILE] is the anchor: the directory that holds it
 * is the package root, so a stale path constant cannot silently point at a
 * directory that no longer holds the sources.
 *
 * Only `src/main` is consulted — never `build/`, which can hold stale
 * generated copies of deleted classes.
 */
object ProductionSources {

    /** A file that lives directly in the app's Kotlin package root. */
    private const val ENTRY_FILE = "MinisApp.kt"

    private val resolved: File? by lazy { discover() }

    /** The app package directory, or null if this is not a source checkout. */
    fun mainRoot(): File? = resolved

    /**
     * The Gradle module directory (the first ancestor with a build script).
     *
     * Tests that read `res/`, `assets/` or `cpp/` must not count `../` by hand:
     * the package depth changed once already, and every miscount turned into a
     * "file not found" that looked like a content failure.
     */
    val moduleDir: File by lazy {
        var dir: File? = resolved
        while (dir != null && !File(dir, "build.gradle.kts").isFile) dir = dir.parentFile
        dir ?: error("module root not found from ${File("").absolutePath}")
    }

    val resDir: File get() = File(moduleDir, "src/main/res")
    val assetsDir: File get() = File(moduleDir, "src/main/assets")
    val cppDir: File get() = File(moduleDir, "src/main/cpp")

    /** Read one production file by its path relative to the package root. */
    fun read(relPath: String): String {
        val root = resolved ?: error("production source root not found from ${File("").absolutePath}")
        val f = File(root, relPath)
        require(f.isFile) { "production source missing: ${f.absolutePath}" }
        return f.readText()
    }

    /** Every `.kt` file under `src/main`, for whole-tree symbol scans. */
    fun allKotlinFiles(): List<File> {
        val root = resolved ?: error("production source root not found")
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    private fun discover(): File? {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (srcRoot in listOf(File(dir, "src/main/java"), File(dir, "app/src/main/java"))) {
                if (!srcRoot.isDirectory) continue
                val pkg = srcRoot.walkTopDown()
                    .onEnter { it.name != "build" }
                    .firstOrNull { it.isFile && it.name == ENTRY_FILE }
                    ?.parentFile
                if (pkg != null) return pkg
            }
            dir = dir.parentFile
        }
        return null
    }
}
