package io.github.zcteo.lynkwake

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement

/** 扫描记录与唤醒记录数据库；两张表各自最多保留 [MAX_ROWS] 条。 */
class WakeLogDb(
    context: Context,
    name: String = DB_NAME
) : SQLiteOpenHelper(context.applicationContext, name, null, DB_VERSION) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_SIGNAL (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                time INTEGER NOT NULL,
                rssi INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_WAKE (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                time INTEGER NOT NULL,
                kind INTEGER NOT NULL,
                trigger INTEGER NOT NULL,
                success INTEGER NOT NULL,
                detail TEXT NOT NULL DEFAULT '',
                screen_on INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_SIGNAL")
        db.execSQL("DROP TABLE IF EXISTS $TABLE_WAKE")
        onCreate(db)
    }

    fun insertSignal(time: Long, rssi: Int) {
        insertAndTrim(
            table = TABLE_SIGNAL,
            sql = "INSERT INTO $TABLE_SIGNAL (time, rssi) VALUES (?, ?)"
        ) { statement ->
            statement.bindLong(1, time)
            statement.bindLong(2, rssi.toLong())
        }
    }

    fun insertWake(
        time: Long,
        kind: WakeState.WakeKind,
        trigger: WakeState.WakeTrigger,
        success: Boolean,
        detail: String,
        screenOn: Boolean
    ) {
        insertAndTrim(
            table = TABLE_WAKE,
            sql = "INSERT INTO $TABLE_WAKE (time, kind, trigger, success, detail, screen_on) VALUES (?, ?, ?, ?, ?, ?)"
        ) { statement ->
            statement.bindLong(1, time)
            statement.bindLong(2, kind.value.toLong())
            statement.bindLong(3, trigger.value.toLong())
            statement.bindLong(4, if (success) 1L else 0L)
            statement.bindString(5, detail)
            statement.bindLong(6, if (screenOn) 1L else 0L)
        }
    }

    fun latestSignal(): WakeState.SignalLog? =
        readableDatabase.rawQuery(
            "SELECT id, time, rssi FROM $TABLE_SIGNAL ORDER BY id DESC LIMIT 1",
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.readSignal() else null
        }

    fun latestWake(): WakeState.WakeLog? =
        readableDatabase.rawQuery(
            "SELECT $WAKE_COLUMNS FROM $TABLE_WAKE ORDER BY id DESC LIMIT 1",
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.readWake() else null
        }

    fun signalPage(beforeId: Long?, limit: Int): List<WakeState.SignalLog> {
        val sql: String
        val args: Array<String>
        if (beforeId == null) {
            sql = "SELECT id, time, rssi FROM $TABLE_SIGNAL ORDER BY id DESC LIMIT ?"
            args = arrayOf(limit.toString())
        } else {
            sql = "SELECT id, time, rssi FROM $TABLE_SIGNAL WHERE id < ? ORDER BY id DESC LIMIT ?"
            args = arrayOf(beforeId.toString(), limit.toString())
        }
        return readableDatabase.rawQuery(sql, args).use { cursor ->
            val rows = ArrayList<WakeState.SignalLog>(minOf(limit, cursor.count))
            while (cursor.moveToNext()) rows.add(cursor.readSignal())
            rows
        }
    }

    fun wakePage(beforeId: Long?, limit: Int): List<WakeState.WakeLog> {
        val sql: String
        val args: Array<String>
        if (beforeId == null) {
            sql = "SELECT $WAKE_COLUMNS FROM $TABLE_WAKE ORDER BY id DESC LIMIT ?"
            args = arrayOf(limit.toString())
        } else {
            sql = "SELECT $WAKE_COLUMNS FROM $TABLE_WAKE WHERE id < ? ORDER BY id DESC LIMIT ?"
            args = arrayOf(beforeId.toString(), limit.toString())
        }
        return readableDatabase.rawQuery(sql, args).use { cursor ->
            val rows = ArrayList<WakeState.WakeLog>(minOf(limit, cursor.count))
            while (cursor.moveToNext()) rows.add(cursor.readWake())
            rows
        }
    }

    private fun insertAndTrim(
        table: String,
        sql: String,
        bind: (SQLiteStatement) -> Unit
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val insert = db.compileStatement(sql)
            val id = try {
                bind(insert)
                insert.executeInsert()
            } finally {
                insert.close()
            }
            val cutoff = id - MAX_ROWS
            if (cutoff > 0) {
                val delete = db.compileStatement("DELETE FROM $table WHERE id <= ?")
                try {
                    delete.bindLong(1, cutoff)
                    delete.executeUpdateDelete()
                } finally {
                    delete.close()
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun android.database.Cursor.readSignal(): WakeState.SignalLog =
        WakeState.SignalLog(
            id = getLong(0),
            time = getLong(1),
            rssi = getInt(2)
        )

    private fun android.database.Cursor.readWake(): WakeState.WakeLog =
        WakeState.WakeLog(
            id = getLong(0),
            time = getLong(1),
            kind = WakeState.WakeKind.fromValue(getInt(2)),
            trigger = WakeState.WakeTrigger.fromValue(getInt(3)),
            success = getInt(4) != 0,
            detail = getString(5).orEmpty(),
            screenOn = getInt(6) != 0
        )

    companion object {
        const val DB_NAME = "lynkwake.db"
        const val DB_VERSION = 1
        const val MAX_ROWS = 10_000
        private const val TABLE_SIGNAL = "signal_logs"
        private const val TABLE_WAKE = "wake_logs"
        private const val WAKE_COLUMNS =
            "id, time, kind, trigger, success, detail, screen_on"
    }
}
