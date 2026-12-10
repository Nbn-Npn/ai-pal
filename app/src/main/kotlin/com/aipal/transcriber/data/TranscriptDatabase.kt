package com.aipal.transcriber.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class TranscriptDatabase(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_TRANSCRIPTS (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_TIMESTAMP INTEGER NOT NULL,
                $COL_DATE_KEY TEXT NOT NULL,
                $COL_SPEAKER TEXT NOT NULL,
                $COL_IS_ME INTEGER NOT NULL,
                $COL_SIMILARITY REAL NOT NULL,
                $COL_TEXT TEXT NOT NULL,
                $COL_DURATION INTEGER NOT NULL,
                $COL_AUDIO_PATH TEXT
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_transcripts_timestamp ON $TABLE_TRANSCRIPTS($COL_TIMESTAMP DESC)")
        db.execSQL("CREATE INDEX idx_transcripts_date ON $TABLE_TRANSCRIPTS($COL_DATE_KEY)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching {
                db.execSQL("ALTER TABLE $TABLE_TRANSCRIPTS ADD COLUMN $COL_AUDIO_PATH TEXT")
            }
        }
    }

    fun insert(entry: TranscriptEntry): TranscriptEntry {
        val values = ContentValues().apply {
            put(COL_TIMESTAMP, entry.timestampMs)
            put(COL_DATE_KEY, entry.dateKey)
            put(COL_SPEAKER, entry.speakerLabel)
            put(COL_IS_ME, if (entry.isMe) 1 else 0)
            put(COL_SIMILARITY, entry.similarity)
            put(COL_TEXT, entry.text)
            put(COL_DURATION, entry.durationMs)
            put(COL_AUDIO_PATH, entry.audioPath)
        }
        val id = writableDatabase.insert(TABLE_TRANSCRIPTS, null, values)
        return entry.copy(id = id)
    }

    fun getAll(): List<TranscriptEntry> {
        val list = mutableListOf<TranscriptEntry>()
        readableDatabase.query(
            TABLE_TRANSCRIPTS,
            null,
            null,
            null,
            null,
            null,
            "$COL_TIMESTAMP DESC"
        ).use { cursor ->
            val idxId = cursor.getColumnIndexOrThrow(COL_ID)
            val idxTs = cursor.getColumnIndexOrThrow(COL_TIMESTAMP)
            val idxDate = cursor.getColumnIndexOrThrow(COL_DATE_KEY)
            val idxSpeaker = cursor.getColumnIndexOrThrow(COL_SPEAKER)
            val idxIsMe = cursor.getColumnIndexOrThrow(COL_IS_ME)
            val idxSim = cursor.getColumnIndexOrThrow(COL_SIMILARITY)
            val idxText = cursor.getColumnIndexOrThrow(COL_TEXT)
            val idxDur = cursor.getColumnIndexOrThrow(COL_DURATION)
            val idxAudio = cursor.getColumnIndex(COL_AUDIO_PATH)

            while (cursor.moveToNext()) {
                list.add(
                    TranscriptEntry(
                        id = cursor.getLong(idxId),
                        timestampMs = cursor.getLong(idxTs),
                        dateKey = cursor.getString(idxDate),
                        speakerLabel = cursor.getString(idxSpeaker),
                        isMe = cursor.getInt(idxIsMe) == 1,
                        similarity = cursor.getFloat(idxSim),
                        text = cursor.getString(idxText),
                        durationMs = cursor.getLong(idxDur),
                        audioPath = if (idxAudio >= 0 && !cursor.isNull(idxAudio)) cursor.getString(idxAudio) else null
                    )
                )
            }
        }
        return list
    }

    fun deleteById(id: Long) {
        writableDatabase.delete(TABLE_TRANSCRIPTS, "$COL_ID = ?", arrayOf(id.toString()))
    }

    fun updateSpeaker(id: Long, isMe: Boolean, speakerLabel: String) {
        val values = ContentValues().apply {
            put(COL_IS_ME, if (isMe) 1 else 0)
            put(COL_SPEAKER, speakerLabel)
        }
        writableDatabase.update(TABLE_TRANSCRIPTS, values, "$COL_ID = ?", arrayOf(id.toString()))
    }

    fun deleteAll() {
        writableDatabase.delete(TABLE_TRANSCRIPTS, null, null)
    }

    companion object {
        private const val DB_NAME = "aipal_transcripts.db"
        private const val DB_VERSION = 2
        private const val TABLE_TRANSCRIPTS = "transcripts"
        private const val COL_ID = "id"
        private const val COL_TIMESTAMP = "timestamp_ms"
        private const val COL_DATE_KEY = "date_key"
        private const val COL_SPEAKER = "speaker_label"
        private const val COL_IS_ME = "is_me"
        private const val COL_SIMILARITY = "similarity"
        private const val COL_TEXT = "text"
        private const val COL_DURATION = "duration_ms"
        private const val COL_AUDIO_PATH = "audio_path"
    }
}
