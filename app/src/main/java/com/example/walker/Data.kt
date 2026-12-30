package com.example.walker

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "visited", primaryKeys = ["x", "y"])
data class VisitedCell(val x: Int, val y: Int, val firstVisit: Long)

@Entity(tableName = "collected")
data class Collected(@PrimaryKey val id: String)

@Entity(tableName = "profile")
data class Profile(@PrimaryKey val id: Int = 1, val xp: Int = 0, val coins: Int = 0)

data class Block(val gx: Int, val gy: Int, val n: Int)

@Dao
interface WalkDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addCell(c: VisitedCell): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addCollected(c: Collected): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun initProfile(p: Profile)
    @Query("UPDATE profile SET xp = xp + :xp, coins = coins + :coins WHERE id = 1")
    suspend fun reward(xp: Int, coins: Int)
    @Query("SELECT * FROM profile WHERE id = 1") fun profile(): Flow<Profile?>
    @Query("SELECT COUNT(*) FROM visited") fun count(): Flow<Int>
    @Query("SELECT * FROM visited WHERE x BETWEEN :x1 AND :x2 AND y BETWEEN :y1 AND :y2 LIMIT 6000")
    suspend fun cellsIn(x1: Int, x2: Int, y1: Int, y2: Int): List<VisitedCell>
    @Query("SELECT x / :f AS gx, y / :f AS gy, COUNT(*) AS n FROM visited WHERE x BETWEEN :x1 AND :x2 AND y BETWEEN :y1 AND :y2 GROUP BY gx, gy LIMIT 8000")
    suspend fun blocksIn(f: Int, x1: Int, x2: Int, y1: Int, y2: Int): List<Block>
    @Query("SELECT * FROM visited") suspend fun allCells(): List<VisitedCell>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addCells(l: List<VisitedCell>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addCollectedAll(l: List<Collected>)
    @Query("SELECT * FROM profile WHERE id = 1") suspend fun profileOnce(): Profile?
    @Query("UPDATE profile SET xp = :xp, coins = :coins WHERE id = 1") suspend fun setProfile(xp: Int, coins: Int)
    @Query("DELETE FROM visited") suspend fun clearCells()
    @Query("DELETE FROM collected") suspend fun clearCollected()
    @Query("SELECT id FROM collected") suspend fun collectedIds(): List<String>
}

@Database(entities = [VisitedCell::class, Collected::class, Profile::class], version = 1, exportSchema = false)
abstract class AppDb : RoomDatabase() { abstract fun dao(): WalkDao }
