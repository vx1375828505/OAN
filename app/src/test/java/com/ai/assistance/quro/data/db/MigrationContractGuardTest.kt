package com.ai.assistance.quro.data.db

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 迁移契约守卫（源码级）。
 *
 * 为什么要钉：Agent 运行时把 DB 从 v15 一路推到 v19，每加一个版本都要同时改三处
 * ——`@Database(version = …)`、`DatabaseVersionGuard.CODE_DB_VERSION`、
 * `addMigrations(…)` 的注册列表。任何一处漏改，编译器都不报错：
 * 漏注册 → 老用户升级时 Room 抛 "Migration not found" 直接起不来；
 * 常量不一致 → 版本守卫误判"数据库来自更新的版本"，把正常安装拦死。
 * 而且 `app/schemas/` 里只有改名前的 12/13/14 快照（目录名仍是
 * `com.openminis.app.data.db.AppDatabase`），v15~v19 没有任何 schema 基线可比，
 * CI 也就无法用快照发现迁移写错——所以只能靠这条源码断言兜底。
 */
class MigrationContractGuardTest {

    private val dbSource: String = ProductionSources.read("data/db/AppDatabase.kt")

    private val guardSource: String = ProductionSources.read("data/db/DatabaseVersionGuard.kt")

    /** `val MIGRATION_15_16 = object : Migration(15, 16)` 形式的全部声明。 */
    private val declarations = Regex(
        """val\s+MIGRATION_(\d+)_(\d+)\s*=\s*object\s*:\s*Migration\(\s*(\d+)\s*,\s*(\d+)\s*\)""",
    ).findAll(dbSource).map { m ->
        Declared(
            name = "MIGRATION_${m.groupValues[1]}_${m.groupValues[2]}",
            declaredFrom = m.groupValues[1].toInt(),
            declaredTo = m.groupValues[2].toInt(),
            argFrom = m.groupValues[3].toInt(),
            argTo = m.groupValues[4].toInt(),
        )
    }.toList()

    private data class Declared(
        val name: String,
        val declaredFrom: Int,
        val declaredTo: Int,
        val argFrom: Int,
        val argTo: Int,
    )

    private val registered: Set<String> = Regex(
        """addMigrations\(([\s\S]*?)\)""",
    ).findAll(dbSource)
        .flatMap { m -> Regex("""MIGRATION_\d+_\d+""").findAll(m.groupValues[1]).map { it.value } }
        .toSet()

    @Test
    fun `database version and guard constant must agree`() {
        val annVersion = Regex("""@Database\b[\s\S]*?version\s*=\s*(\d+)""")
            .find(dbSource)?.groupValues?.get(1)?.toIntOrNull()
        val codeVersion = Regex("""CODE_DB_VERSION\s*=\s*(\d+)""")
            .find(guardSource)?.groupValues?.get(1)?.toIntOrNull()
        assertTrue("@Database(version = …) not found", annVersion != null)
        assertTrue("CODE_DB_VERSION not found", codeVersion != null)
        assertEquals(
            "@Database version must equal DatabaseVersionGuard.CODE_DB_VERSION",
            codeVersion,
            annVersion,
        )
    }

    @Test
    fun `migration name must match its constructor arguments`() {
        val mismatched = declarations.filter {
            it.declaredFrom != it.argFrom || it.declaredTo != it.argTo
        }
        assertTrue(
            "name/args mismatch (copy-paste hazard): " + mismatched.joinToString { it.name },
            mismatched.isEmpty(),
        )
    }

    @Test
    fun `every declared migration is registered`() {
        val missing = declarations.map { it.name }.filter { it !in registered }.sorted()
        if (missing.isNotEmpty()) {
            fail("declared but not passed to addMigrations(...): " + missing.joinToString())
        }
    }

    @Test
    fun `forward migration chain is continuous up to code version`() {
        val codeVersion = Regex("""CODE_DB_VERSION\s*=\s*(\d+)""")
            .find(guardSource)!!.groupValues[1].toInt()
        val forward = declarations.filter { it.argTo == it.argFrom + 1 }
            .associate { it.argFrom to it.argTo }
        val gaps = (1 until codeVersion).filter { !forward.containsKey(it) }
        if (gaps.isNotEmpty()) {
            fail(
                "missing forward migration steps: " + gaps.joinToString { "$it->${it + 1}" } +
                    " (code version $codeVersion)",
            )
        }
    }

    /**
     * Schema-snapshot baseline guard (added 2026-12-07).
     *
     * After the package rename to com.ai.assistance.quro, the Room-exported
     * snapshots for v15..v19 were never committed, so a wrong migration SQL was
     * invisible to CI. The snapshots are in `app/schemas/` now; this assertion
     * keeps the next version bump from repeating the mistake: forget the
     * snapshot -> red, snapshot version disagrees with the code -> red,
     * placeholder file instead of a real export -> red.
     */
    @Test
    fun `committed schema snapshot exists for the current database version`() {
        val codeVersion = Regex("""CODE_DB_VERSION\s*=\s*(\d+)""")
            .find(guardSource)!!.groupValues[1].toInt()
        val dir = File(
            ProductionSources.moduleDir,
            "schemas/com.ai.assistance.quro.data.db.AppDatabase",
        )
        val snapshot = File(dir, "$codeVersion.json")
        assertTrue(
            "missing Room schema snapshot ${snapshot.name}: bumping the database version also " +
                "requires committing the export produced by the Room schema upload step in build.yml " +
                "(expected under ${dir.relativeTo(ProductionSources.moduleDir)}/)",
            snapshot.isFile,
        )
        val json = snapshot.readText()
        assertEquals(
            "database.version inside the snapshot must equal CODE_DB_VERSION",
            codeVersion,
            Regex(""""version"\s*:\s*(\d+)""").find(json)?.groupValues?.get(1)?.toIntOrNull(),
        )
        assertTrue(
            "snapshot must be a real Room export (entities + createSql), not a placeholder",
            json.contains("\"entities\"") && json.contains("\"createSql\""),
        )
    }

    @Test
    fun `chain endpoints cover the whole history`() {
        assertTrue("no migrations declared at all", declarations.isNotEmpty())
        val lowest = declarations.minOf { it.argFrom }
        assertEquals("chain must start at version 1", 1, lowest)
    }
}
