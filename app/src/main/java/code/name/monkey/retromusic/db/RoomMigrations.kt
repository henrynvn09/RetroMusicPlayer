package code.name.monkey.retromusic.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_23_24 = object : Migration(23, 24) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("DROP TABLE LyricsEntity")
        database.execSQL("DROP TABLE BlackListStoreEntity")
    }
}

val MIGRATION_24_25 = object : Migration(24, 25) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `imported_albums` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `name` TEXT NOT NULL,
                `folder_uri` TEXT NOT NULL,
                `manifest_doc_uri` TEXT NOT NULL,
                `manifest_last_modified` INTEGER NOT NULL,
                `cover_uri` TEXT,
                `date_imported` INTEGER NOT NULL,
                `last_played` INTEGER NOT NULL,
                `sync_error` TEXT
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `imported_track_groups` (
                `group_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `album_id` INTEGER NOT NULL,
                `name` TEXT NOT NULL,
                `repeat_count` INTEGER NOT NULL,
                `order_index` INTEGER NOT NULL,
                `collapsed` INTEGER NOT NULL,
                FOREIGN KEY(`album_id`) REFERENCES `imported_albums`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_imported_track_groups_album_id` ON `imported_track_groups` (`album_id`)"
        )
        database.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `imported_track_entries` (
                `entry_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `album_id` INTEGER NOT NULL,
                `group_id` INTEGER,
                `order_index` INTEGER NOT NULL,
                `relative_path` TEXT NOT NULL,
                `repeat_count` INTEGER NOT NULL,
                `media_store_id` INTEGER NOT NULL,
                `song_uri` TEXT NOT NULL,
                `file_path` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `artist_id` INTEGER NOT NULL,
                `artist_name` TEXT NOT NULL,
                `album_name` TEXT NOT NULL,
                `media_album_id` INTEGER NOT NULL,
                `duration` INTEGER NOT NULL,
                `track_number` INTEGER NOT NULL,
                `year` INTEGER NOT NULL,
                `date_modified` INTEGER NOT NULL,
                `composer` TEXT NOT NULL,
                `album_artist` TEXT NOT NULL,
                `is_missing` INTEGER NOT NULL,
                FOREIGN KEY(`album_id`) REFERENCES `imported_albums`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_imported_track_entries_album_id` ON `imported_track_entries` (`album_id`)"
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_imported_track_entries_group_id` ON `imported_track_entries` (`group_id`)"
        )
    }
}