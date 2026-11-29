package org.nov0caina.sounder.online.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ExcludedRecommendationDao {

    @Query("SELECT * FROM excluded_recommendations ORDER BY excluded_at DESC")
    fun observeAll(): Flow<List<ExcludedRecommendationEntity>>

    @Query("SELECT * FROM excluded_recommendations ORDER BY excluded_at DESC")
    suspend fun getAll(): List<ExcludedRecommendationEntity>

    @Query("SELECT COUNT(*) FROM excluded_recommendations")
    fun observeCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: ExcludedRecommendationEntity)

    @Query("DELETE FROM excluded_recommendations WHERE entry_key = :entryKey")
    suspend fun deleteByKey(entryKey: String)

    @Query("DELETE FROM excluded_recommendations")
    suspend fun clearAll()
}
