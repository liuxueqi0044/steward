package dev.steward

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "task_runs", indices = [
    Index("status"), Index(value = ["status", "wakePkg", "wakeConversation"])
])
data class TaskRun(
    @PrimaryKey val taskId: String,
    val source: String = "", val conversation: String = "", val kind: String = "", val cmdId: String = "",
    val goal: String = "", val status: String = "RUNNING",
    val episode: Int = 1, val maxEpisodes: Int = 1, val totalSteps: Int = 0,
    val planJson: String = "", val scratchpad: String = "", val episodeSummary: String = "",
    val repliedNotification: Boolean = false,
    val wakePkg: String = "", val wakeConversation: String = "", val wakeInstruction: String = "",
    val wakeAtMs: Long = 0L, val scheduleKind: String = "", val scheduleSpec: String = "",
    val createdAt: Long = System.currentTimeMillis(), val updatedAt: Long = createdAt,
    val episodeSteps: Int = 0, val activeMs: Long = 0L, val wakeEvent: String = "",
    val pendingAction: Boolean = false, val scratchStreak: Int = 0,
    val episodeTraceJson: String = "", val terminalResult: String = ""
)

@Entity(tableName = "memory_facts", indices = [
    Index(value = ["scope", "entity", "factKey"], unique = true), Index("expiresAt")
])
data class MemoryFact(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val scope: String, val entity: String, val factKey: String, val content: String,
    val updatedAt: Long, val expiresAt: Long
)

@Entity(tableName = "action_ledger", indices = [Index(value = ["pkg", "createdAt"]), Index("taskId")])
data class ActionEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val taskId: String, val pkg: String, val targetKey: String, val actionType: String,
    val contentHash: String, val summary: String, val createdAt: Long = System.currentTimeMillis()
)

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE task_runs (
            taskId TEXT NOT NULL PRIMARY KEY,
            source TEXT NOT NULL, conversation TEXT NOT NULL, kind TEXT NOT NULL, cmdId TEXT NOT NULL,
            goal TEXT NOT NULL, status TEXT NOT NULL,
            episode INTEGER NOT NULL, maxEpisodes INTEGER NOT NULL, totalSteps INTEGER NOT NULL,
            planJson TEXT NOT NULL, scratchpad TEXT NOT NULL, episodeSummary TEXT NOT NULL,
            repliedNotification INTEGER NOT NULL,
            wakePkg TEXT NOT NULL, wakeConversation TEXT NOT NULL, wakeInstruction TEXT NOT NULL,
            wakeAtMs INTEGER NOT NULL, scheduleKind TEXT NOT NULL, scheduleSpec TEXT NOT NULL,
            createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL,
            episodeSteps INTEGER NOT NULL, activeMs INTEGER NOT NULL, wakeEvent TEXT NOT NULL,
            pendingAction INTEGER NOT NULL, scratchStreak INTEGER NOT NULL,
            episodeTraceJson TEXT NOT NULL, terminalResult TEXT NOT NULL)""")
        db.execSQL("CREATE INDEX index_task_runs_status ON task_runs(status)")
        db.execSQL("CREATE INDEX index_task_runs_status_wakePkg_wakeConversation ON task_runs(status,wakePkg,wakeConversation)")
        db.execSQL("""CREATE TABLE memory_facts (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            scope TEXT NOT NULL, entity TEXT NOT NULL, factKey TEXT NOT NULL, content TEXT NOT NULL,
            updatedAt INTEGER NOT NULL, expiresAt INTEGER NOT NULL)""")
        db.execSQL("CREATE UNIQUE INDEX index_memory_facts_scope_entity_factKey ON memory_facts(scope,entity,factKey)")
        db.execSQL("CREATE INDEX index_memory_facts_expiresAt ON memory_facts(expiresAt)")
        db.execSQL("""CREATE TABLE action_ledger (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            taskId TEXT NOT NULL, pkg TEXT NOT NULL, targetKey TEXT NOT NULL, actionType TEXT NOT NULL,
            contentHash TEXT NOT NULL, summary TEXT NOT NULL, createdAt INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX index_action_ledger_pkg_createdAt ON action_ledger(pkg,createdAt)")
        db.execSQL("CREATE INDEX index_action_ledger_taskId ON action_ledger(taskId)")
        FactIndex.install(db)
    }
}

/** Room 2.6 doesn't model FTS5. Both creation paths install this index in the schema transaction. */
internal object FactIndex : RoomDatabase.Callback() {
    override fun onCreate(db: SupportSQLiteDatabase) = install(db)

    fun install(db: SupportSQLiteDatabase) {
        // A failed CREATE VIRTUAL TABLE can leave a schema entry inside Room's transaction.
        // Inspect the platform SQLite build before issuing the one and only CREATE.
        fun supports(pragma: String, flag: String) = db.query(pragma).use { cursor ->
            var found = false
            while (cursor.moveToNext()) {
                if (cursor.getString(0) == flag) {
                    found = true
                    break
                }
            }
            found
        }
        // Android can omit compile-option diagnostics even when an extension is present.
        if (supports("PRAGMA module_list", "fts5") || supports("PRAGMA compile_options", "ENABLE_FTS5")) {
            db.execSQL("CREATE VIRTUAL TABLE memory_facts_fts USING fts5(entity,factKey,content,grams)")
        } else {
            db.execSQL("CREATE VIRTUAL TABLE memory_facts_fts USING fts4(entity,factKey,content,grams,tokenize=unicode61)")
        }
        // unicode61 treats unspaced Chinese as a single token. Index adjacent Han characters
        // at write time, so a keyword inside a sentence can be found with a plain MATCH.
        val insert = """INSERT INTO memory_facts_fts(rowid,entity,factKey,content,grams)
            VALUES (new.id,new.entity,new.factKey,new.content,(
                WITH RECURSIVE body(txt) AS (SELECT new.entity || ' ' || new.factKey || ' ' || new.content),
                    positions(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM positions,body WHERE i < length(txt))
                SELECT group_concat(substr(txt,i,2),' ') FROM positions,body
                WHERE unicode(substr(txt,i,1)) BETWEEN 13312 AND 40959
            ));"""
        val delete = "DELETE FROM memory_facts_fts WHERE rowid=old.id;"
        db.execSQL("CREATE TRIGGER facts_ai AFTER INSERT ON memory_facts BEGIN $insert END")
        db.execSQL("CREATE TRIGGER facts_au AFTER UPDATE ON memory_facts BEGIN $delete $insert END")
        db.execSQL("CREATE TRIGGER facts_ad AFTER DELETE ON memory_facts BEGIN $delete END")
    }
}
