package com.newoether.agora.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Archive capture and restore access for the semantic embedding state. Export reads the current
 * vectors plus the metadata that keeps them valid; restore upserts validated rows and recomputes
 * the projected counts, so a filtered import can never leave stale counters behind.
 */
@Dao
interface SemanticEmbeddingArchiveDao {
    @Query("SELECT COUNT(*) FROM embeddings e WHERE $CURRENT_EMBEDDING")
    suspend fun countCurrentEmbeddings(): Int

    @Query("SELECT id FROM messages WHERE id IN (:messageIds)")
    suspend fun getExistingMessageIds(messageIds: List<String>): List<String>

    @Query("SELECT id FROM conversations WHERE id IN (:conversationIds)")
    suspend fun getExistingConversationIds(conversationIds: List<String>): List<String>

    @Query("SELECT * FROM semantic_sources WHERE messageId IN (:messageIds)")
    suspend fun getSourcesByMessageIds(messageIds: List<String>): List<SemanticSourceEntity>

    @Query("SELECT * FROM semantic_conversations WHERE conversationId IN (:conversationIds)")
    suspend fun getSemanticConversationsByIds(conversationIds: List<String>): List<SemanticConversationEntity>

    @Query("SELECT * FROM semantic_model_conversations WHERE modelId IN (:modelIds)")
    suspend fun getModelConversationsByModelIds(modelIds: List<String>): List<SemanticModelConversationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLedgerRows(rows: List<SemanticIndexLedgerEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSemanticConversations(rows: List<SemanticConversationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSources(rows: List<SemanticSourceEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModelConversations(rows: List<SemanticModelConversationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEmbeddings(rows: List<EmbeddingEntity>)

    @Query("DELETE FROM embeddings WHERE modelId IN (:modelIds)")
    suspend fun deleteEmbeddingsForModels(modelIds: List<String>): Int

    @Query("DELETE FROM semantic_model_conversations WHERE modelId IN (:modelIds)")
    suspend fun deleteModelConversationsForModels(modelIds: List<String>): Int

    @Query("DELETE FROM semantic_sources WHERE conversationId IN (:conversationIds)")
    suspend fun deleteSourcesForConversations(conversationIds: List<String>): Int

    @Query("DELETE FROM semantic_conversations WHERE conversationId IN (:conversationIds)")
    suspend fun deleteSemanticConversations(conversationIds: List<String>): Int

    @Query(
        "UPDATE semantic_model_conversations SET cachedCount = COALESCE((SELECT COUNT(*) FROM embeddings e " +
            "WHERE e.modelId = semantic_model_conversations.modelId AND e.messageId IN (" +
            "SELECT m.id FROM messages m WHERE m.conversationId = semantic_model_conversations.conversationId)), 0) " +
            "WHERE modelId IN (:modelIds) AND conversationId IN (:conversationIds)",
    )
    suspend fun recomputeCachedCounts(modelIds: List<String>, conversationIds: List<String>): Int

    @Query(
        "UPDATE semantic_conversations SET eligibleCount = (SELECT COUNT(*) FROM semantic_sources s " +
            "WHERE s.conversationId = semantic_conversations.conversationId AND s.eligible = 1) " +
            "WHERE conversationId IN (:conversationIds)",
    )
    suspend fun recomputeEligibleCounts(conversationIds: List<String>): Int
}