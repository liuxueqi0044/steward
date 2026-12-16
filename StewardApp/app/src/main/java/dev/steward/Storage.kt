package dev.steward

import android.content.Context
import androidx.room.*
import androidx.sqlite.db.SupportSQLiteQuery
import dev.steward.core.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "events", indices = [Index(value = ["dedup"], unique = true), Index("state"), Index("batch")])
data class Event(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val dedup: String, val packageName: String, val conversation: String, val text: String,
    val timestamp: Long, val key: String, val kind: String, val state: String = "QUEUED",
    val batch: String = "", val note: String = "", val changed: Long = System.currentTimeMillis()
) {
    fun signal() = Signal(id, packageName, conversation, text, timestamp, key, kind)
}

@Entity(tableName = "skills")
data class SkillRow(@PrimaryKey val skillId: String, val body: String, val changed: Long)

@Entity(tableName = "memory")
data class Memory(@PrimaryKey val lane: String, val lastReply: String, val savedAt: Long)

@Entity(tableName = "transfers")
data class Transfer(@PrimaryKey val taskId: String, val ticket: String, val localFile: String? = null,
                    val remoteName: String? = null, val parseInvoice: Boolean = false,
                    val error: String = "", val attempts: Int = 0)

@Entity(tableName = "app_topology", primaryKeys = ["from_state","intent_label","to_state"])
data class Transition(val from_state: String, val intent_label: String, val action_json: String, val to_state: String,
                      val success_count: Int, val avg_ms: Double, val pkg: String) {
    fun edge() = Edge(from_state, to_state, action_json, avg_ms, success_count, intent_label)
}

@Dao
interface Ledger {
    @Query("SELECT * FROM task_runs WHERE taskId=:id")
    suspend fun runById(id: String): TaskRun?
    @Upsert suspend fun saveRun(run: TaskRun)
    @Query("UPDATE events SET state=:state, note=:note, changed=:at WHERE batch=:id")
    suspend fun updateBatch(id: String, state: String, note: String, at: Long)
    @Transaction suspend fun saveWait(run: TaskRun) {
        saveRun(run)
        updateBatch(run.taskId, run.status, if (run.status == "WAITING_USER") "等待本人验证" else "等待对方回复", run.updatedAt)
    }
    @Query("""SELECT * FROM task_runs WHERE status='WAITING_REPLY' AND wakePkg=:pkg AND wakeConversation=:chat
        AND wakeAtMs>:now AND updatedAt<=:arrived ORDER BY updatedAt,taskId LIMIT 1""")
    suspend fun waitingReply(pkg: String, chat: String, now: Long, arrived: Long): TaskRun?
    @Query("UPDATE task_runs SET status='RUNNING' WHERE taskId=:id AND status='RESUMING' AND updatedAt=:at")
    suspend fun beginResume(id: String, at: Long): Int
    @Query("SELECT * FROM task_runs WHERE status=:status ORDER BY createdAt,taskId")
    suspend fun runsWithStatus(status: String): List<TaskRun>
    @Query("SELECT * FROM events WHERE batch=:id ORDER BY id")
    suspend fun eventsForBatch(id: String): List<Event>
    @Query("UPDATE task_runs SET status=:status,updatedAt=:at WHERE taskId=:id")
    suspend fun markRun(id: String, status: String, at: Long)

    @Query("SELECT * FROM memory_facts WHERE scope=:scope AND entity=:entity AND factKey=:factKey")
    suspend fun fact(scope: String, entity: String, factKey: String): MemoryFact?
    @Upsert suspend fun upsertFactById(row: MemoryFact)
    @Transaction
    suspend fun putFact(row: MemoryFact) {
        // Room's @Upsert matches the primary key, not the composite unique index.
        val old = fact(row.scope, row.entity, row.factKey)
        upsertFactById(row.copy(id = old?.id ?: 0L))
    }
    @RawQuery suspend fun searchFacts(query: SupportSQLiteQuery): List<MemoryFact>
    @Insert suspend fun addAction(row: ActionEntry): Long
    @Query("SELECT * FROM action_ledger WHERE pkg=:pkg AND createdAt>=:since ORDER BY createdAt DESC,id DESC LIMIT 10")
    suspend fun recentActions(pkg: String, since: Long): List<ActionEntry>
    @Query("SELECT * FROM action_ledger WHERE taskId=:id ORDER BY id")
    suspend fun actionsForTask(id: String): List<ActionEntry>

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(row: Event): Long
    @Query("SELECT * FROM events WHERE state='QUEUED' ORDER BY id") suspend fun pending(): List<Event>
    @Query("SELECT * FROM events WHERE state='RUNNING' ORDER BY id") suspend fun interrupted(): List<Event>
    @Query("SELECT dedup FROM events WHERE id=:id") suspend fun eventKey(id: Long): String?
    @Query("SELECT * FROM events WHERE dedup=:key LIMIT 1") suspend fun duplicate(key: String): Event?
    @Query("""SELECT * FROM events WHERE packageName=:pkg AND conversation=:chat
        AND kind IN ('NOTIFICATION','SENT') AND id < :beforeId AND (`key`=:notificationKey OR :notificationKey IS NULL)
        ORDER BY id DESC LIMIT 100""")
    suspend fun conversation(pkg: String, chat: String, notificationKey: String?, beforeId: Long): List<Event>
    @Query("DELETE FROM events WHERE substr(batch,1,5)!='rule_' AND state IN ('DONE','SENT') AND changed < :beforeMs")
    suspend fun pruneEvents(beforeMs: Long): Int
    @Query("DELETE FROM memory_facts WHERE expiresAt<=:now")
    suspend fun expireFacts(now: Long): Int
    @Query("""DELETE FROM task_runs WHERE substr(taskId,1,5)!='rule_' AND status IN ('DONE','PARKED','CANCELLED') AND updatedAt < :beforeMs
        AND NOT EXISTS (SELECT 1 FROM transfers WHERE transfers.taskId=task_runs.taskId)""")
    suspend fun pruneRuns(beforeMs: Long)
    @Query("DELETE FROM action_ledger WHERE createdAt < :beforeMs")
    suspend fun pruneActions(beforeMs: Long)
    @Transaction
    suspend fun prune(beforeMs: Long): Int {
        expireFacts(System.currentTimeMillis())
        pruneRuns(beforeMs)
        pruneActions(beforeMs)
        return pruneEvents(beforeMs)
    }
    @Transaction
    suspend fun recordReply(signal: Signal, text: String, channel: String) {
        val now = System.currentTimeMillis()
        remember(Memory(signal.memoryKey, text, now))
        insert(Event(dedup = "sent:${signal.id}", packageName = signal.packageName,
            conversation = signal.conversation, text = text, timestamp = now, key = signal.key,
            kind = "SENT", state = "DONE", note = channel))
    }
    @Query("SELECT * FROM events ORDER BY id DESC LIMIT 24") fun recent(): Flow<List<Event>>
    @Query("SELECT count(*) FROM transfers") fun waiting(): Flow<Int>
    @Query("SELECT count(*) FROM skills") fun skillCount(): Flow<Int>
    @Query("UPDATE events SET state=:state, batch=:batch, note=:note, changed=:at WHERE id IN (:ids)")
    suspend fun update(ids: List<Long>, state: String, batch: String, note: String, at: Long = System.currentTimeMillis())
    @Query("SELECT COUNT(*) FROM events WHERE id IN (:ids) AND state='QUEUED'")
    suspend fun queuedCount(ids: List<Long>): Int
    @Transaction
    suspend fun claim(ids: List<Long>, batch: String, note: String): Boolean {
        if (ids.isEmpty() || queuedCount(ids) != ids.size) return false
        update(ids, "RUNNING", batch, note)
        return true
    }
    @Query("SELECT * FROM skills ORDER BY changed DESC,skillId") suspend fun skills(): List<SkillRow>
    @Upsert suspend fun store(row: SkillRow)
    @Query("SELECT * FROM memory WHERE lane=:lane") suspend fun memory(lane: String): Memory?
    @Upsert suspend fun remember(row: Memory)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun queue(row: Transfer)
    @Query("SELECT * FROM transfers ORDER BY rowid") suspend fun transfers(): List<Transfer>
    @Query("DELETE FROM transfers WHERE taskId=:id") suspend fun ack(id: String)
    @Query("UPDATE events SET state='DONE',note=note || char(10) || '电脑已确认收到',changed=:at WHERE batch=:id AND state='PENDING_SYNC'")
    suspend fun markDelivered(id: String, at: Long)
    @Transaction
    suspend fun delivered(id: String) {
        markDelivered(id, System.currentTimeMillis())
        ack(id)
    }
    @Query("UPDATE events SET state='PARKED',note=note || char(10) || :note,changed=:at WHERE batch=:id")
    suspend fun markToolFailure(id: String, note: String, at: Long)
    @Transaction
    suspend fun rejectedTool(id: String, note: String) {
        val at = System.currentTimeMillis()
        markToolFailure(id, note, at)
        markRun(id, "PARKED", at)
        ack(id)
    }
    @Query("UPDATE transfers SET error=:message,attempts=attempts+1 WHERE taskId=:id")
    suspend fun failed(id: String, message: String)
    @Query("SELECT * FROM app_topology WHERE pkg=:pkg") suspend fun edges(pkg: String): List<Transition>
    @Query("SELECT * FROM app_topology WHERE from_state=:src AND intent_label=:label AND to_state=:dst LIMIT 1")
    suspend fun edge(src: String, label: String, dst: String): Transition?
    @Upsert suspend fun store(row: Transition)

    @Transaction
    suspend fun learn(row: Transition) {
        val old = edge(row.from_state, row.intent_label, row.to_state)
        store(if (old == null) row else row.copy(success_count = old.success_count + 1,
            avg_ms = (old.avg_ms * old.success_count + row.avg_ms) / (old.success_count + 1)))
    }

    @Transaction
    suspend fun finish(ids: List<Long>, state: String, batch: String, note: String, transfer: Transfer?) {
        val at = System.currentTimeMillis()
        update(ids, state, batch, note, at)
        when (state) {
            "PENDING_SYNC", "DONE" -> markRun(batch, "DONE", at)
            "PARKED", "CANCELLED" -> markRun(batch, state, at)
            "FAILED" -> markRun(batch, "PARKED", at)
        }
        if (transfer != null) queue(transfer)
    }
}

@Database(entities = [Event::class, SkillRow::class, Memory::class, Transfer::class, Transition::class,
    TaskRun::class, MemoryFact::class, ActionEntry::class], version = 2, exportSchema = true)
abstract class StewardDb : RoomDatabase() {
    abstract fun ledger(): Ledger
    companion object {
        fun get(ctx: Context): StewardDb = (ctx.applicationContext as StewardApplication).database
        fun builder(ctx: Context, name: String = "steward.db") =
            Room.databaseBuilder(ctx.applicationContext, StewardDb::class.java, name)
                .addMigrations(MIGRATION_1_2)
                .addCallback(FactIndex)
    }
}

class StewardApplication : android.app.Application() {
    val database: StewardDb by lazy {
        StewardDb.builder(this).build()
    }
}
