package dev.steward

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class StorageMigrationTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun createV1(name: String) {
        val json = checkNotNull(javaClass.getResourceAsStream("/dev.steward.StewardDb/1.json"))
            .bufferedReader().use { it.readText() }
        val schema = JSONObject(json).getJSONObject("database")
        app.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            val tables = schema.getJSONArray("entities")
            for (i in 0 until tables.length()) {
                val table = tables.getJSONObject(i)
                fun create(obj: JSONObject) {
                    db.execSQL(obj.getString("createSql").replace("\${TABLE_NAME}", table.getString("tableName")))
                }
                create(table)
                val indices = table.getJSONArray("indices")
                for (j in 0 until indices.length()) create(indices.getJSONObject(j))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL("""INSERT INTO events VALUES
                (45,'old-message','com.im','客户甲','历史消息',345,'key','NOTIFICATION','PENDING_SYNC','t1','待同步',456)""")
            db.execSQL("INSERT INTO skills VALUES ('invoice','技能内容',789)")
            db.execSQL("INSERT INTO memory VALUES ('com.im|客户甲','回复原文',12)")
            db.execSQL("INSERT INTO transfers VALUES ('t1','{}','old.pdf','账单.pdf',1,'电脑离线',2)")
            db.execSQL("INSERT INTO app_topology VALUES ('home','会话','{}','chat',3,15.5,'com.im')")
            db.version = schema.getInt("version")
        }
    }

    @Test fun upgradePreservesAllFiveTablesAndInstallsSearch() = runBlocking(Dispatchers.IO) {
        val name = "upgrade-v1.db"
        createV1(name)
        val db = StewardDb.builder(app, name).build()
        try {
            // Opening through Room runs the registered migration and validates every table and index.
            assertEquals(2, db.openHelper.writableDatabase.version)
            val dao = db.ledger()
            val event = Event(45, "old-message", "com.im", "客户甲", "历史消息", 345,
                "key", "NOTIFICATION", "PENDING_SYNC", "t1", "待同步", 456)
            assertEquals(event, dao.duplicate(event.dedup))
            assertEquals(-1L, dao.insert(event.copy(id = 0)))
            assertEquals(listOf(SkillRow("invoice", "技能内容", 789)), dao.skills())
            assertEquals(Memory("com.im|客户甲", "回复原文", 12), dao.memory("com.im|客户甲"))
            assertEquals(listOf(Transfer("t1", "{}", "old.pdf", "账单.pdf", true, "电脑离线", 2)), dao.transfers())
            assertEquals(Transition("home", "会话", "{}", "chat", 3, 15.5, "com.im"), dao.edges("com.im").single())
            dao.delivered("t1")
            assertEquals("DONE", dao.eventsForBatch("t1").single().state)
            assertTrue(dao.transfers().isEmpty())
            verifyIndex(db)
        } finally {
            db.close()
            app.deleteDatabase(name)
        }
    }

    @Test fun newDatabaseUsesBestAvailableFtsAndPersistsCheckpoints() = runBlocking(Dispatchers.IO) {
        val name = "new-v2.db"
        val db = StewardDb.builder(app, name).build()
        val run = TaskRun("task", status = "WAITING_REPLY", maxEpisodes = 3, episode = 2, totalSteps = 18,
            episodeSteps = 2, activeMs = 7250, scratchpad = "进度", episodeSummary = "摘要",
            repliedNotification = true, wakePkg = "com.im", wakeConversation = "客户甲", wakeAtMs = 123456)
        val row = Event(dedup = "key", packageName = "com.im", conversation = "客户甲", text = "指令",
            timestamp = 123, key = "key", kind = "COMMAND", batch = run.taskId, state = "RUNNING")
        try {
            verifyIndex(db)
            db.ledger().saveRun(run)
            db.ledger().insert(row)
        } finally {
            db.close()
        }
        val reopened = StewardDb.builder(app, name).build()
        try {
            val dao = reopened.ledger()
            assertEquals(run, dao.runsWithStatus("WAITING_REPLY").single())
            val id = dao.eventsForBatch("task").single().id
            dao.finish(listOf(id), "PENDING_SYNC", "task", "待上传", Transfer("task", "{}"))
            assertEquals("PENDING_SYNC", dao.eventsForBatch("task").single().state)
            assertEquals("DONE", dao.runById("task")?.status)
            assertTrue(dao.runById("task")!!.repliedNotification)
            dao.saveRun(TaskRun("waiting", status = "WAITING_USER", createdAt = 0))
            dao.saveRun(TaskRun("expired", status = "DONE", createdAt = 0))
            dao.prune(Long.MAX_VALUE)
            assertNotNull(dao.runById("waiting"))
            assertNotNull(dao.runById("task"))
            assertNull(dao.runById("expired"))
        } finally {
            reopened.close()
            app.deleteDatabase(name)
        }
    }

    @Test fun missingFts5UsesFts4WithTheSameTriggers() = runBlocking(Dispatchers.IO) {
        val db = Room.inMemoryDatabaseBuilder(app, StewardDb::class.java).build()
        try {
            val sql = db.openHelper.writableDatabase
            var virtualTables = 0
            FactIndex.install(object : SupportSQLiteDatabase by sql {
                override fun query(query: String): Cursor {
                    assertTrue(query in setOf("PRAGMA module_list", "PRAGMA compile_options"))
                    return MatrixCursor(arrayOf("compile_options")).apply { addRow(arrayOf("ENABLE_FTS4")) }
                }
                override fun execSQL(sql: String) {
                    assertFalse("Unsupported DDL must not be attempted", "USING fts5" in sql)
                    if (sql.startsWith("CREATE VIRTUAL TABLE")) virtualTables++
                    db.openHelper.writableDatabase.execSQL(sql)
                }
            })
            assertEquals(1, virtualTables)
            verifyIndex(db, forceFallback = true)
        } finally {
            db.close()
        }
    }

    private suspend fun verifyIndex(db: StewardDb, forceFallback: Boolean = false) {
        val sql = db.openHelper.writableDatabase
        // Probe a separate disposable connection, never create trial schema in a migration.
        val supportsFts5 = !forceFallback && android.database.sqlite.SQLiteDatabase.create(null as android.database.sqlite.SQLiteDatabase.CursorFactory?).use { probe ->
            try {
                probe.execSQL("CREATE VIRTUAL TABLE probe USING fts5(content)")
                true
            } catch (e: android.database.sqlite.SQLiteException) {
                if (!e.message.orEmpty().contains("no such module: fts5", ignoreCase = true)) throw e
                false
            }
        }
        val ddl = sql.query("SELECT sql FROM sqlite_master WHERE name='memory_facts_fts'").use {
            assertTrue(it.moveToFirst())
            it.getString(0)
        }
        assertTrue(ddl, ddl.contains(if (supportsFts5) "USING fts5" else "USING fts4"))
        val dao = db.ledger()
        suspend fun matches(term: String) = dao.searchFacts(SimpleSQLiteQuery(
            """SELECT f.* FROM memory_facts_fts JOIN memory_facts f ON f.id=memory_facts_fts.rowid
                WHERE memory_facts_fts MATCH ?""", arrayOf(term)))
        val row = MemoryFact(scope = "global", entity = "客户甲", factKey = "饮品",
            content = "平时喜欢喝咖啡和红茶", updatedAt = 1, expiresAt = 100)
        dao.putFact(row)
        val id = matches("咖啡").single().id
        dao.putFact(row.copy(content = "改成喝果汁", updatedAt = 2))
        assertTrue(matches("咖啡").isEmpty())
        assertEquals(id, matches("果汁").single().id)
        assertEquals(1, dao.expireFacts(100))
        sql.query("SELECT COUNT(*) FROM memory_facts_fts").use {
            assertTrue(it.moveToFirst())
            assertEquals(0, it.getInt(0))
        }
    }
}
