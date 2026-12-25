package com.ai.assistance.quro.config.audit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/**
 * The DB-level revert claim on real SQLite (sqlite-jdbc), running the
 * exact statements [ConfigAuditLog] runs: one conditional UPDATE is
 * the cross-process arbiter, so a second claimant within the lease
 * updates zero rows, an expired lease can be taken over, and only the
 * token holder can release or flip the row to `reverted`.
 */
class ConfigAuditRevertClaimTest {

    private fun db(): Connection = DriverManager.getConnection("jdbc:sqlite::memory:")

    private fun insert(c: Connection, id: String, status: String) {
        c.prepareStatement(
            "INSERT INTO config_audit (id, at, actor, scope, key, old_value, new_value, status) " +
                "VALUES (?, 1000, 'agent', 'appearance', 'appearance.theme', '\"light\"', '\"dark\"', ?)",
        ).use { st ->
            st.setString(1, id)
            st.setString(2, status)
            st.executeUpdate()
        }
    }

    private fun update(c: Connection, sql: String, vararg args: Any): Int =
        c.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, v -> st.setObject(i + 1, v) }
            st.executeUpdate()
        }

    private fun claim(c: Connection, id: String, now: Long): Int = update(
        c,
        ConfigAuditLog.CLAIM_REVERT_SQL,
        now,
        id,
        now - ConfigAuditLog.REVERT_CLAIM_LEASE_MS,
    )

    private fun row(c: Connection, id: String): Pair<String, Long?> =
        c.prepareStatement(
            "SELECT status, revert_claimed_at FROM config_audit WHERE id = ?",
        ).use { st ->
            st.setString(1, id)
            st.executeQuery().use { rs ->
                assertTrue(rs.next())
                val claimed = rs.getLong(2)
                // wasNull() reports on the LAST column read, so capture
                // it before getString(1) overwrites it.
                val claimedWasNull = rs.wasNull()
                rs.getString(1) to if (claimedWasNull) null else claimed
            }
        }

    @Test
    fun `only one claimant wins within the lease and only it can flip the row`() {
        db().use { c ->
            c.createStatement().use { it.execute(ConfigAuditLog.CREATE_TABLE) }
            insert(c, "a", "applied")

            val t0 = 1_000_000L
            assertEquals(1, claim(c, "a", t0))
            // A concurrent or cross-process revert loses: zero rows.
            assertEquals(0, claim(c, "a", t0 + 1_000))
            assertEquals("applied" to t0, row(c, "a"))

            // The loser cannot release or flip with its own token.
            assertEquals(
                0,
                update(c, ConfigAuditLog.RELEASE_REVERT_CLAIM_SQL, "a", t0 + 1_000),
            )
            assertEquals(
                0,
                update(c, ConfigAuditLog.MARK_REVERTED_SQL, "a", t0 + 1_000),
            )
            assertEquals("applied" to t0, row(c, "a"))

            // The holder flips and clears the claim in one statement.
            assertEquals(1, update(c, ConfigAuditLog.MARK_REVERTED_SQL, "a", t0))
            assertEquals("reverted" to null, row(c, "a"))
            // A reverted row can never be claimed again.
            assertEquals(0, claim(c, "a", t0 + 2_000))
        }
    }

    @Test
    fun `release frees the row at once and an expired lease can be taken over`() {
        db().use { c ->
            c.createStatement().use { it.execute(ConfigAuditLog.CREATE_TABLE) }
            insert(c, "b", "applied")
            insert(c, "c", "rejected")

            val t0 = 2_000_000L
            assertEquals(1, claim(c, "b", t0))
            assertEquals(1, update(c, ConfigAuditLog.RELEASE_REVERT_CLAIM_SQL, "b", t0))
            assertEquals("applied" to null, row(c, "b"))
            // Immediately claimable again after a release.
            assertEquals(1, claim(c, "b", t0 + 500))

            // Still held one millisecond before the lease expires...
            val expiry = t0 + 500 + ConfigAuditLog.REVERT_CLAIM_LEASE_MS
            assertEquals(0, claim(c, "b", expiry - 1))
            // ...and takeable once it has (crashed claimant recovery).
            assertEquals(1, claim(c, "b", expiry))
            assertEquals("applied" to expiry, row(c, "b"))
            // The previous holder's token no longer releases anything.
            assertEquals(
                0,
                update(c, ConfigAuditLog.RELEASE_REVERT_CLAIM_SQL, "b", t0 + 500),
            )

            // Only applied rows are claimable.
            assertEquals(0, claim(c, "c", t0))
            assertEquals(0, claim(c, "missing", t0))
        }
    }

    @Test
    fun `a legacy table gains the claim column and old rows stay unclaimed`() {
        db().use { c ->
            // The table before the claim (and readable) columns existed.
            c.createStatement().use {
                it.execute(
                    """
                    CREATE TABLE config_audit (
                        id TEXT PRIMARY KEY, at INTEGER NOT NULL, actor TEXT NOT NULL,
                        session_id TEXT, scope TEXT NOT NULL, key TEXT NOT NULL,
                        old_value TEXT NOT NULL, new_value TEXT NOT NULL,
                        confirmed_at INTEGER, status TEXT NOT NULL,
                        revert_of TEXT, caption TEXT
                    )
                    """.trimIndent(),
                )
            }
            insert(c, "old", "applied")
            val columns = c.createStatement().use { st ->
                st.executeQuery("PRAGMA table_info(config_audit)").use { rs ->
                    buildSet { while (rs.next()) add(rs.getString("name")) }
                }
            }
            ConfigAuditLog.missingColumnMigrations(columns).forEach { sql ->
                c.createStatement().use { it.execute(sql) }
            }
            assertNull(row(c, "old").second)
            assertEquals(1, claim(c, "old", 3_000_000L))
        }
    }
}
