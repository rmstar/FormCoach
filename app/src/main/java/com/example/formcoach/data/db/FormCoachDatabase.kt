package com.example.formcoach.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        LifterProfileEntity::class,
        BaselineEntity::class,
        SessionEntity::class,
        SetEntity::class,
        RepEntity::class,
        FaultEntity::class,
        CueLogEntity::class,
        CoachReportEntity::class,
        SnippetEntity::class,
        FeedbackEntity::class,
        GroundTruthRepLabelEntity::class,
        SetEvalRatingEntity::class,
        IssueQuestionEntity::class
    ],
    version = FormCoachDatabase.SCHEMA_VERSION,
    exportSchema = false
)
abstract class FormCoachDatabase : RoomDatabase() {
    abstract fun dao(): FormCoachDao

    suspend fun clearAllUserTables() {
        val d = dao()
        d.deleteAllEvalRatings()
        d.deleteAllGroundTruthLabels()
        d.deleteAllFeedback()
        d.deleteAllBaselines()
        d.deleteAllSessions()
        d.deleteAllProfiles()
    }

    companion object {
        /**
         * The database format this build reads and writes. Raise `versionCode` in `app/build.gradle.kts` together
         * with it: Android then refuses to install an older build over this one, and builds made before
         * 2026-12-11 erase the whole database when they meet a newer format.
         */
        const val SCHEMA_VERSION = 13

        const val DATABASE_NAME = "formcoach.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sets ADD COLUMN proxy_video_uri TEXT")
                db.execSQL("ALTER TABLE sets ADD COLUMN notes TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sets_status ON sets(status)")

                db.execSQL("ALTER TABLE coach_reports ADD COLUMN prompt_tokens INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE coach_reports ADD COLUMN candidates_tokens INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE coach_reports ADD COLUMN thoughts_tokens INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE coach_reports ADD COLUMN cached_tokens INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE coach_reports ADD COLUMN actual_cost_usd REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE coach_reports ADD COLUMN schema_failed_raw_output TEXT")

                db.execSQL("ALTER TABLE feedback ADD COLUMN report_id INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE feedback ADD COLUMN issue_index INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE feedback ADD COLUMN issue_fault_id TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_feedback_report_id_issue_index ON feedback(report_id, issue_index)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `ground_truth_rep_labels` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `set_id` INTEGER NOT NULL,
                        `rep_number` INTEGER NOT NULL,
                        `fault_ids_json` TEXT NOT NULL,
                        `max_severity` INTEGER NOT NULL,
                        `primary_fault_clip_sec` REAL,
                        `is_deliberate_fault` INTEGER NOT NULL,
                        `free_text_note` TEXT NOT NULL,
                        `labeled_blind` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL,
                        FOREIGN KEY(`set_id`) REFERENCES `sets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_ground_truth_rep_labels_set_id_rep_number` ON `ground_truth_rep_labels` (`set_id`, `rep_number`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `set_eval_ratings` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `set_id` INTEGER NOT NULL,
                        `report_id` INTEGER NOT NULL,
                        `variant_tag` TEXT NOT NULL,
                        `issue_ratings_json` TEXT NOT NULL,
                        `actionability_score` INTEGER NOT NULL,
                        `created_at` INTEGER NOT NULL,
                        FOREIGN KEY(`set_id`) REFERENCES `sets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_set_eval_ratings_set_id` ON `set_eval_ratings` (`set_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_set_eval_ratings_report_id` ON `set_eval_ratings` (`report_id`)")
            }
        }

        /** v3: per-set lifter RPE rating (nullable, so existing workout history is preserved untouched). */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sets ADD COLUMN user_rpe REAL")
            }
        }

        /** v4: remembers when the lifter picked the variation so repairs / AI reviews never relabel it. */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sets ADD COLUMN variant_user_selected INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v5: exact fault moment + metric unit per detected fault (nullable; existing faults keep working). */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE faults ADD COLUMN moment_ms INTEGER")
                db.execSQL("ALTER TABLE faults ADD COLUMN metric_unit TEXT")
            }
        }

        /** v6: rep count recovered without per-rep measurements (count-only fallback); existing sets default to 0. */
        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sets ADD COLUMN count_only_reps INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v7 (ASK-6): follow-up questions on feedback cards; existing data is untouched. */
        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `issue_questions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `set_id` INTEGER NOT NULL,
                        `issue_key` TEXT NOT NULL,
                        `question` TEXT NOT NULL,
                        `answer` TEXT NOT NULL,
                        `asked_by_voice` INTEGER NOT NULL,
                        `used_video` INTEGER NOT NULL,
                        `model` TEXT NOT NULL,
                        `prompt_tokens` INTEGER NOT NULL,
                        `candidates_tokens` INTEGER NOT NULL,
                        `thoughts_tokens` INTEGER NOT NULL,
                        `cached_tokens` INTEGER NOT NULL,
                        `cost_usd` REAL NOT NULL,
                        `latency_ms` INTEGER NOT NULL,
                        `created_at` INTEGER NOT NULL,
                        FOREIGN KEY(`set_id`) REFERENCES `sets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_issue_questions_set_id_issue_key` ON `issue_questions` (`set_id`, `issue_key`)")
            }
        }

        /** v8 (FB-1, FB-4, FB-5, FB-7, FB-8): how each set was analyzed, a relabelled lift, and the AI review's labels. */
        val MIGRATION_7_8: Migration = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existing = mutableSetOf<String>()
                db.query("PRAGMA table_info(`sets`)").use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    while (c.moveToNext()) existing += c.getString(nameIdx)
                }
                fun add(column: String, definition: String) {
                    if (column !in existing) db.execSQL("ALTER TABLE sets ADD COLUMN $column $definition")
                }
                add("analysis_source", "TEXT NOT NULL DEFAULT 'MEASURED'")
                add("analysis_reason", "TEXT NOT NULL DEFAULT 'NONE'")
                add("filmed_as_lift", "TEXT")
                add("lift_relabel_undone", "INTEGER NOT NULL DEFAULT 0")
                add("ai_detected_lift", "TEXT")
                add("ai_rep_times_json", "TEXT")
                add("ai_lifter_box_json", "TEXT")
            }
        }

        /** v9 (FRG-1): how much of each set the camera followed; existing sets get it on their next re-check. */
        val MIGRATION_8_9: Migration = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                var present = false
                db.query("PRAGMA table_info(`sets`)").use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    while (c.moveToNext()) if (c.getString(nameIdx) == "follow_score_json") present = true
                }
                if (!present) db.execSQL("ALTER TABLE sets ADD COLUMN follow_score_json TEXT")
            }
        }

        /** v10 (PLT-1): caches Gemini's single-frame barbell plate anchor box JSON per set. */
        val MIGRATION_9_10: Migration = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                var present = false
                db.query("PRAGMA table_info(`sets`)").use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    while (c.moveToNext()) if (c.getString(nameIdx) == "ai_plate_box_json") present = true
                }
                if (!present) db.execSQL("ALTER TABLE sets ADD COLUMN ai_plate_box_json TEXT")
            }
        }

        /**
         * v11 (CUE-10): whether a cue's audio playback actually started. Existing rows become "not spoken",
         * because earlier builds could not tell real playback from cues simulated after the set.
         */
        val MIGRATION_10_11: Migration = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                var present = false
                db.query("PRAGMA table_info(`cue_logs`)").use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    while (c.moveToNext()) if (c.getString(nameIdx) == "spoken") present = true
                }
                if (!present) db.execSQL("ALTER TABLE cue_logs ADD COLUMN spoken INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v12 (S2S-4): which set an AI review was compared with. Existing reviews get none: they were compared
         * with up to three earlier reviews of the lift, not with one set.
         */
        val MIGRATION_11_12: Migration = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                var present = false
                db.query("PRAGMA table_info(`coach_reports`)").use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    while (c.moveToNext()) if (c.getString(nameIdx) == "compared_with_set_id") present = true
                }
                if (!present) db.execSQL("ALTER TABLE coach_reports ADD COLUMN compared_with_set_id INTEGER")
            }
        }

        /**
         * v13 (VAR-3, M_VAR1): one-tap squat variation suggested when a single AI review differs from the
         * stored variation; existing sets default to null.
         */
        val MIGRATION_12_13: Migration = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                var present = false
                db.query("PRAGMA table_info(`sets`)").use { c ->
                    val nameIdx = c.getColumnIndex("name")
                    while (c.moveToNext()) if (c.getString(nameIdx) == "ai_suggested_variant") present = true
                }
                if (!present) db.execSQL("ALTER TABLE sets ADD COLUMN ai_suggested_variant TEXT")
            }
        }

        val ALL_MIGRATIONS: Array<Migration>
            get() = arrayOf(
                MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8,
                MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13
            )

        /**
         * The app's database builder for the file [name]. There is deliberately no destructive fallback: a format
         * this build cannot read (written by a newer build, or missing a migration) makes opening fail with Room's
         * error and leaves the file as it is. Until 2026-12-11 the builder dropped every table in that case.
         */
        fun builderFor(context: Context, name: String): RoomDatabase.Builder<FormCoachDatabase> =
            Room.databaseBuilder(context.applicationContext, FormCoachDatabase::class.java, name)
                .addMigrations(*ALL_MIGRATIONS)

        @Volatile
        private var instance: FormCoachDatabase? = null

        fun getInstance(context: Context): FormCoachDatabase {
            return instance ?: synchronized(this) {
                instance ?: builderFor(context, DATABASE_NAME)
                    .build()
                    .also { instance = it }
            }
        }

        fun createInMemory(context: Context): FormCoachDatabase {
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                FormCoachDatabase::class.java
            ).allowMainThreadQueries().build()
        }
    }
}
