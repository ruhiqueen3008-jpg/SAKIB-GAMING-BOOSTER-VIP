package com.sakib.gamingbooster.vip.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "games")
data class GameEntity(
    @PrimaryKey val packageName: String,
    val displayName: String,
    val lastPlayedAt: Long = 0L,
    val isManual: Boolean = false
)

@Entity(tableName = "game_profiles")
data class GameProfileEntity(
    @PrimaryKey val packageName: String,
    val profileJson: String,
    val updatedAt: Long
)

@Dao
interface GameDao {
    @Query("SELECT * FROM games ORDER BY lastPlayedAt DESC, displayName ASC")
    fun observeGames(): Flow<List<GameEntity>>

    @Query("SELECT * FROM games WHERE packageName = :pkg LIMIT 1")
    suspend fun getGame(pkg: String): GameEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGames(games: List<GameEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGame(game: GameEntity)

    @Query("DELETE FROM games WHERE packageName = :pkg")
    suspend fun deleteGame(pkg: String)

    @Query("UPDATE games SET lastPlayedAt = :ts WHERE packageName = :pkg")
    suspend fun recordLaunch(pkg: String, ts: Long)
}

@Dao
interface ProfileDao {
    @Query("SELECT * FROM game_profiles")
    fun observeAll(): Flow<List<GameProfileEntity>>

    @Query("SELECT * FROM game_profiles WHERE packageName = :pkg LIMIT 1")
    suspend fun getProfile(pkg: String): GameProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: GameProfileEntity)

    @Query("DELETE FROM game_profiles WHERE packageName = :pkg")
    suspend fun delete(pkg: String)

    @Query("DELETE FROM game_profiles")
    suspend fun clearAll()
}

@Database(
    entities = [GameEntity::class, GameProfileEntity::class],
    version = 1,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun gameDao(): GameDao
    abstract fun profileDao(): ProfileDao
}
