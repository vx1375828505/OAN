package com.ai.assistance.quro.config.audit

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.ai.assistance.quro.config.readable.ReadableSummary
import com.ai.assistance.quro.logging.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * SQLite-backed rolling log of config changes. Mirrors iOS
 * `ConfigAuditLog`.
 *
 * Storage: a dedicated `minis-config-audit.db` next to the chat db.
 * Keeping it separate means the audit table never gets caught in
 * sync-dirty queries and can be wiped independently if it ever
 * corrupts. Capacity: most-recent 1000 rows; older rows are pruned in
 * the same transaction as each insert.
 *
 * Threading: every method synchronizes on the helper, so multi-thread
 * inserts from the offload server worker pool are safe. Reads return
 * detached value objects.
 */
class ConfigAuditLog private constructor(context: Context) {

    private val helper = Helper(context.applicationContext)

    /** Bumped on every insert / mark / clear so UI observers refresh. */
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private val revCounter = AtomicInteger(0)

    private fun bumpRevision() {
        _revision.value = revCounter.incrementAndGet()
    }

    /** Insert a new audit entry. Caps the table at [MAX_ROWS] in the same tx. */
    @Synchronized
    fun append(entry: ConfigAuditEntry) {
        val db = helper.writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val cv = ContentValues().apply {
                put(COL_ID, entry.id)
                put(COL_AT, entry.at)
                put(COL_ACTOR, entry.actor.raw)
                if (entry.sessionId != null) put(COL_SESSION_ID, entry.sessionId) else putNull(COL_SESSION_ID)
                put(COL_SCOPE, entry.scope)
                put(COL_KEY, entry.key)
                put(COL_OLD_VALUE, entry.oldValueJSON)
                put(COL_NEW_VALUE, entry.newValueJSON)
                if (entry.confirmedAt != null) put(COL_CONFIRMED_AT, entry.confirmedAt) else putNull(COL_CONFIRMED_AT)
                put(COL_STATUS, entry.status.raw)
                if (entry.revertOf != null) put(COL_REVERT_OF, entry.revertOf) else putNull(COL_REVERT_OF)
                if (!entry.caption.isNullOrEmpty()) put(COL_CAPTION, entry.caption) else putNull(COL_CAPTION)
                if (helper.readableColumn) {
                    val readable = entry.readable?.jsonString()
                    if (readable != null) put(COL_READABLE, readable) else putNull(COL_READABLE)
                }
            }
            db.insertWithOnConflict(TABLE, null, cv, SQLiteDatabase.CONFLICT_REPLACE)

            // Rolling cap — drop everything older than the 1000th row.
            db.execSQL(
                """
                DELETE FROM $TABLE WHERE $COL_ID NOT IN (
                  SELECT $COL_ID FROM $TABLE ORDER BY $COL_AT DESC LIMIT $MAX_ROWS
                )
                """.trimIndent()
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bumpRevision()
    }

    /**
     * Atomically claim the right to revert [id], across processes: one
     * conditional UPDATE stamps [COL_REVERT_CLAIMED_AT] only while the
     * row is still `applied` and unclaimed (or its claim lease has
     * expired), so two processes racing the same revert cannot both
     * win — SQLite executes the statement atomically. Returns the
     * claim token (the stamp) to pass to [releaseRevertClaim] /
     * [markReverted], or null when the row is missing, not `applied`,
     * or already claimed within the lease. The lease bounds a crashed
     * claimant: after [REVERT_CLAIM_LEASE_MS] the row can be claimed
     * again instead of being stuck un-revertable forever. The status
     * stays `applied` while claimed, so no reader needs a new state.
     *
     * If the claim column could not be added (see [Helper.onOpen]),
     * this degrades to the pre-claim behaviour — the claim always
     * succeeds and only the caller's in-process guard applies — rather
     * than making every revert fail over a missing column.
     */
    @Synchronized
    fun claimRevert(
        id: String,
        nowMs: Long = System.currentTimeMillis(),
        leaseMs: Long = REVERT_CLAIM_LEASE_MS,
    ): Long? {
        val db = helper.writableDatabase
        if (!helper.revertClaimColumn) return nowMs
        val rows = db.compileStatement(CLAIM_REVERT_SQL).use { st ->
            st.bindLong(1, nowMs)
            st.bindString(2, id)
            st.bindLong(3, nowMs - leaseMs)
            st.executeUpdateDelete()
        }
        return if (rows == 1) nowMs else null
    }

    /**
     * Give up a claim from [claimRevert] without reverting (the revert
     * was rejected, timed out, or failed), so it can be retried at
     * once instead of after the lease. Conditional on [token]: a
     * claimant whose lease was taken over cannot clear the new claim.
     */
    @Synchronized
    fun releaseRevertClaim(id: String, token: Long): Boolean {
        val db = helper.writableDatabase
        if (!helper.revertClaimColumn) return false
        val rows = db.compileStatement(RELEASE_REVERT_CLAIM_SQL).use { st ->
            st.bindString(1, id)
            st.bindLong(2, token)
            st.executeUpdateDelete()
        }
        return rows == 1
    }

    /**
     * Mark an entry as `reverted` (preserves history; no row deletion).
     * With a [token] from [claimRevert] the flip is conditional on
     * still holding that claim and clears it in the same statement;
     * returns false when the claim was lost (lease taken over), in
     * which case the row is left for the current claimant. Without a
     * token this is the legacy unconditional flip.
     */
    @Synchronized
    fun markReverted(id: String, token: Long? = null): Boolean {
        val db = helper.writableDatabase
        val rows = if (token != null && helper.revertClaimColumn) {
            db.compileStatement(MARK_REVERTED_SQL).use { st ->
                st.bindString(1, id)
                st.bindLong(2, token)
                st.executeUpdateDelete()
            }
        } else {
            val cv = ContentValues().apply { put(COL_STATUS, ConfigAuditStatus.REVERTED.raw) }
            db.update(TABLE, cv, "$COL_ID = ?", arrayOf(id))
        }
        if (rows == 1) bumpRevision()
        return rows == 1
    }

    /** Wipe all rows. Surfaced as a manual UI action; never via CLI. */
    @Synchronized
    fun clearAll() {
        val db = helper.writableDatabase
        db.delete(TABLE, null, null)
        bumpRevision()
    }

    /** Most-recent first. `limit` is clamped to [MAX_ROWS]. */
    @Synchronized
    fun recent(limit: Int = 200, scope: String? = null): List<ConfigAuditEntry> {
        val cap = limit.coerceIn(1, MAX_ROWS)
        val db = helper.readableDatabase
        val sql = buildString {
            append("SELECT ${selectColumns()} FROM $TABLE")
            if (scope != null) append(" WHERE $COL_SCOPE = ?")
            append(" ORDER BY $COL_AT DESC LIMIT ?")
        }
        val args: Array<String> = if (scope != null) arrayOf(scope, cap.toString()) else arrayOf(cap.toString())
        val out = ArrayList<ConfigAuditEntry>()
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) decode(c)?.let(out::add)
        }
        return out
    }

    @Synchronized
    fun get(id: String): ConfigAuditEntry? {
        val db = helper.readableDatabase
        db.rawQuery(
            "SELECT ${selectColumns()} FROM $TABLE WHERE $COL_ID = ?",
            arrayOf(id),
        ).use { c ->
            if (c.moveToNext()) return decode(c)
        }
        return null
    }

    /** Total row count + capacity. UI shows "X / 1000 used". */
    @Synchronized
    fun usage(): Usage {
        val db = helper.readableDatabase
        var count = 0
        db.rawQuery("SELECT COUNT(*) FROM $TABLE", null).use { c ->
            if (c.moveToNext()) count = c.getInt(0)
        }
        return Usage(count = count, capacity = MAX_ROWS)
    }

    data class Usage(val count: Int, val capacity: Int)

    /** Call after opening the database: [Helper.readableColumn] is set in onOpen. */
    private fun selectColumns(): String = if (helper.readableColumn) COLUMNS else LEGACY_COLUMNS

    private fun decode(c: android.database.Cursor): ConfigAuditEntry? {
        val statusRaw = c.getStringOrNull(COL_STATUS_IDX) ?: return null
        val status = ConfigAuditStatus.fromRaw(statusRaw) ?: return null
        return ConfigAuditEntry(
            id = c.getString(COL_ID_IDX),
            at = c.getLong(COL_AT_IDX),
            actor = ConfigAuditActor.fromRaw(c.getString(COL_ACTOR_IDX)),
            sessionId = c.getStringOrNull(COL_SESSION_ID_IDX),
            scope = c.getString(COL_SCOPE_IDX),
            key = c.getString(COL_KEY_IDX),
            oldValueJSON = c.getString(COL_OLD_VALUE_IDX),
            newValueJSON = c.getString(COL_NEW_VALUE_IDX),
            confirmedAt = if (c.isNull(COL_CONFIRMED_AT_IDX)) null else c.getLong(COL_CONFIRMED_AT_IDX),
            status = status,
            revertOf = c.getStringOrNull(COL_REVERT_OF_IDX),
            caption = c.getStringOrNull(COL_CAPTION_IDX),
            readable = if (c.columnCount > COL_READABLE_IDX) {
                ReadableSummary.decode(c.getStringOrNull(COL_READABLE_IDX))
            } else {
                null
            },
        )
    }

    private fun android.database.Cursor.getStringOrNull(idx: Int): String? =
        if (isNull(idx)) null else getString(idx)

    private class Helper(context: Context) : SQLiteOpenHelper(
        context,
        File(context.applicationContext.filesDir, DB_NAME).absolutePath,
        null,
        DB_VERSION,
    ) {
        /**
         * false only if the `readable` column is missing and could not be
         * added; reads and writes then use the pre-readable column list so
         * the log keeps working without the descriptions.
         */
        @Volatile var readableColumn = true

        /** Same fallback contract as [readableColumn], for the revert claim. */
        @Volatile var revertClaimColumn = true

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(CREATE_TABLE)
            db.execSQL("CREATE INDEX idx_audit_at ON $TABLE($COL_AT DESC)")
            db.execSQL("CREATE INDEX idx_audit_scope ON $TABLE($COL_SCOPE, $COL_AT DESC)")
            db.execSQL("CREATE INDEX idx_audit_revert_of ON $TABLE($COL_REVERT_OF)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // No version bump so far — see [DB_VERSION]. Future schema bumps
            // land here.
        }

        /**
         * [T-config-readable] Never throw on a downgrade. SQLiteOpenHelper's
         * default throws, which would make the audit log (and the Logs
         * screen) fail to open after installing an older build. Every schema
         * change here only ADDS nullable columns, which an older build ignores
         * because it names its columns explicitly, so keeping the newer schema
         * is safe and loses nothing.
         */
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

        /**
         * [T-config-readable] Add the `readable` column to a table created
         * before it existed. Idempotent, and runs on every open — the same
         * pattern as the iOS audit log's ALTER TABLE — so it needs no version
         * bump: see [DB_VERSION] for why a bump would be unsafe.
         */
        override fun onOpen(db: SQLiteDatabase) {
            super.onOpen(db)
            val columns = HashSet<String>()
            try {
                db.rawQuery("PRAGMA table_info($TABLE)", null).use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    while (c.moveToNext()) columns.add(c.getString(nameIdx))
                }
                val migrations = missingColumnMigrations(columns)
                if (migrations.isNotEmpty() && !db.isReadOnly) {
                    migrations.forEach(db::execSQL)
                    columns.add(COL_READABLE)
                    columns.add(COL_REVERT_CLAIMED_AT)
                    AppLogger.info(TAG, "added missing audit columns")
                }
            } catch (t: Throwable) {
                // Never block the log over the descriptions: fall back to the
                // pre-readable columns (see [readableColumn]).
                AppLogger.error(TAG, "audit column check failed: ${t.message}")
            }
            readableColumn = COL_READABLE in columns
            revertClaimColumn = COL_REVERT_CLAIMED_AT in columns
        }
    }

    companion object {
        private const val TAG = "ConfigAuditLog"
        private const val DB_NAME = "minis-config-audit.db"

        /**
         * Stays 1 on purpose. Builds before [T-config-readable] use the
         * default SQLiteOpenHelper.onDowngrade, which THROWS: bumping this
         * would make an older build unable to open the audit log after a
         * downgrade. New nullable columns are added idempotently in
         * Helper.onOpen instead (see [missingColumnMigrations]), and older
         * builds ignore them because they name their columns explicitly.
         */
        private const val DB_VERSION = 1
        private const val MAX_ROWS = 1000

        private const val TABLE = "config_audit"
        private const val COL_ID = "id"
        private const val COL_AT = "at"
        private const val COL_ACTOR = "actor"
        private const val COL_SESSION_ID = "session_id"
        private const val COL_SCOPE = "scope"
        private const val COL_KEY = "key"
        private const val COL_OLD_VALUE = "old_value"
        private const val COL_NEW_VALUE = "new_value"
        private const val COL_CONFIRMED_AT = "confirmed_at"
        private const val COL_STATUS = "status"
        private const val COL_REVERT_OF = "revert_of"
        private const val COL_CAPTION = "caption"

        /**
         * Epoch millis of the in-flight revert claim on this row, or
         * NULL. Nullable with no DEFAULT, added idempotently in
         * Helper.onOpen like [COL_READABLE]; older builds ignore it
         * because they name their columns explicitly. See [claimRevert].
         */
        private const val COL_REVERT_CLAIMED_AT = "revert_claimed_at"

        /**
         * How long a revert claim blocks another claimant. Must cover
         * the confirmation wait (120s once front-of-queue, longer
         * queued behind other dialogs) plus apply; the caller's
         * in-process guard covers this process regardless, so the
         * lease only arbitrates cross-process claims and crash
         * recovery.
         */
        internal const val REVERT_CLAIM_LEASE_MS: Long = 15 * 60 * 1000L

        // The claim statements, shared verbatim with the JDBC tests so
        // the atomicity contract is exercised on real SQLite.
        internal const val CLAIM_REVERT_SQL =
            "UPDATE $TABLE SET $COL_REVERT_CLAIMED_AT = ? WHERE $COL_ID = ? " +
                "AND $COL_STATUS = 'applied' " +
                "AND ($COL_REVERT_CLAIMED_AT IS NULL OR $COL_REVERT_CLAIMED_AT <= ?)"
        internal const val RELEASE_REVERT_CLAIM_SQL =
            "UPDATE $TABLE SET $COL_REVERT_CLAIMED_AT = NULL WHERE $COL_ID = ? " +
                "AND $COL_STATUS = 'applied' AND $COL_REVERT_CLAIMED_AT = ?"
        internal const val MARK_REVERTED_SQL =
            "UPDATE $TABLE SET $COL_STATUS = 'reverted', $COL_REVERT_CLAIMED_AT = NULL " +
                "WHERE $COL_ID = ? AND $COL_STATUS = 'applied' " +
                "AND $COL_REVERT_CLAIMED_AT = ?"

        /**
         * [T-config-readable] ReadableSummary JSON. Nullable with no DEFAULT:
         * NULL means "written before readable descriptions existed".
         */
        private const val COL_READABLE = "readable"

        /** Current DDL for a fresh install. */
        internal val CREATE_TABLE = """
            CREATE TABLE $TABLE (
                $COL_ID            TEXT PRIMARY KEY,
                $COL_AT            INTEGER NOT NULL,
                $COL_ACTOR         TEXT NOT NULL,
                $COL_SESSION_ID    TEXT,
                $COL_SCOPE         TEXT NOT NULL,
                $COL_KEY           TEXT NOT NULL,
                $COL_OLD_VALUE     TEXT NOT NULL,
                $COL_NEW_VALUE     TEXT NOT NULL,
                $COL_CONFIRMED_AT  INTEGER,
                $COL_STATUS        TEXT NOT NULL,
                $COL_REVERT_OF     TEXT,
                $COL_CAPTION       TEXT,
                $COL_REVERT_CLAIMED_AT INTEGER,
                $COL_READABLE      TEXT
            )
        """.trimIndent()

        /**
         * Statements that bring a table with [existingColumns] up to date.
         * Empty when nothing is missing, so running it twice is a no-op.
         */
        internal fun missingColumnMigrations(existingColumns: Set<String>): List<String> =
            buildList {
                if (COL_REVERT_CLAIMED_AT !in existingColumns) {
                    add("ALTER TABLE $TABLE ADD COLUMN $COL_REVERT_CLAIMED_AT INTEGER")
                }
                if (COL_READABLE !in existingColumns) {
                    add("ALTER TABLE $TABLE ADD COLUMN $COL_READABLE TEXT")
                }
            }

        // Cursor column indexes match the SELECT order below.
        internal const val COLUMNS =
            "$COL_ID, $COL_AT, $COL_ACTOR, $COL_SESSION_ID, $COL_SCOPE, $COL_KEY, " +
                "$COL_OLD_VALUE, $COL_NEW_VALUE, $COL_CONFIRMED_AT, $COL_STATUS, " +
                "$COL_REVERT_OF, $COL_CAPTION, $COL_READABLE"
        /** The column list before [T-config-readable]; see [Helper.readableColumn]. */
        private const val LEGACY_COLUMNS =
            "$COL_ID, $COL_AT, $COL_ACTOR, $COL_SESSION_ID, $COL_SCOPE, $COL_KEY, " +
                "$COL_OLD_VALUE, $COL_NEW_VALUE, $COL_CONFIRMED_AT, $COL_STATUS, " +
                "$COL_REVERT_OF, $COL_CAPTION"
        private const val COL_ID_IDX = 0
        private const val COL_AT_IDX = 1
        private const val COL_ACTOR_IDX = 2
        private const val COL_SESSION_ID_IDX = 3
        private const val COL_SCOPE_IDX = 4
        private const val COL_KEY_IDX = 5
        private const val COL_OLD_VALUE_IDX = 6
        private const val COL_NEW_VALUE_IDX = 7
        private const val COL_CONFIRMED_AT_IDX = 8
        private const val COL_STATUS_IDX = 9
        private const val COL_REVERT_OF_IDX = 10
        private const val COL_CAPTION_IDX = 11
        private const val COL_READABLE_IDX = 12

        @Volatile private var INSTANCE: ConfigAuditLog? = null

        fun init(context: Context): ConfigAuditLog {
            INSTANCE?.let { return it }
            synchronized(this) {
                INSTANCE?.let { return it }
                val l = ConfigAuditLog(context)
                INSTANCE = l
                AppLogger.info(TAG, "audit log opened (cap=$MAX_ROWS)")
                return l
            }
        }

        fun get(): ConfigAuditLog =
            INSTANCE ?: error("ConfigAuditLog not initialized; call init() from Application.onCreate")
    }
}
