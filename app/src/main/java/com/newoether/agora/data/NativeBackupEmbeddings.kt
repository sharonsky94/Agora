package com.newoether.agora.data

import android.content.Context
import androidx.room.withTransaction
import com.newoether.agora.AgoraApplication
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.EmbeddingEntity
import com.newoether.agora.data.local.SemanticConversationEntity
import com.newoether.agora.data.local.SemanticIndexLedgerEntity
import com.newoether.agora.data.local.SemanticModelConversationEntity
import com.newoether.agora.data.local.SemanticSourceEntity
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import java.util.Base64

/**
 * Optional `embeddings` archive category: computed embedding vectors plus the semantic-index
 * metadata that keeps them valid (ledger generations, source eligibility, per-model counts).
 * Vectors and source prefixes are base64 inside JSON. The model file itself is never exported;
 * model settings travel through the portable settings allowlist. Scheduled automatic backups do
 * not select this category; only an explicit export choice includes it.
 */
@Serializable
internal data class SemanticEmbeddingArchivePayload(
    val version: Int = CURRENT_PAYLOAD_VERSION,
    val ledger: List<SemanticLedgerEntry> = emptyList(),
    val embeddings: List<SemanticEmbeddingEntry> = emptyList(),
    val sources: List<SemanticSourceEntry> = emptyList(),
    val conversations: List<SemanticConversationEntry> = emptyList(),
    val modelConversations: List<SemanticModelConversationEntry> = emptyList(),
) {
    companion object {
        const val CURRENT_PAYLOAD_VERSION = 1
    }
}

@Serializable
internal data class SemanticLedgerEntry(
    val modelId: String,
    val state: String,
    val sourceRevision: Long,
    val completedRevision: Long,
    val reconcileRevision: Long,
    val updatedAt: Long,
    val generation: Long,
)

@Serializable
internal data class SemanticEmbeddingEntry(
    val messageId: String,
    val modelId: String,
    /** Base64 of the little-endian float32 vector Room stores in the embeddings BLOB column. */
    val vector: String,
    val chunkText: String,
    val dimension: Int,
    val sourceFingerprint: String? = null,
    val generation: Long = 0L,
)

@Serializable
internal data class SemanticSourceEntry(
    val messageId: String,
    val conversationId: String,
    val eligible: Boolean,
    /** Base64 of the semantic source prefix bytes maintenance embeds without message bodies. */
    val prefix: String,
    val sourceFingerprint: String? = null,
    val searchLength: Int,
    val historyEligible: Boolean,
)

@Serializable
internal data class SemanticConversationEntry(
    val conversationId: String,
    val sourceRevision: Long = 0L,
    val eligibleCount: Int = 0,
    val cacheEligible: Boolean,
)

@Serializable
internal data class SemanticModelConversationEntry(
    val modelId: String,
    val conversationId: String,
    val cachedCount: Int,
    val indexedRevision: Long,
)

/** The rows an import actually writes after archive/target validation. */
internal data class SemanticEmbeddingRestorePlan(
    val ledger: List<SemanticLedgerEntry>,
    val embeddings: List<SemanticEmbeddingEntry>,
    val sources: List<SemanticSourceEntry>,
    val conversations: List<SemanticConversationEntry>,
    val modelConversations: List<SemanticModelConversationEntry>,
) {
    val modelIds: Set<String> =
        ledger.mapTo(hashSetOf()) { it.modelId } + embeddings.mapTo(hashSetOf()) { it.modelId }
    val conversationIds: Set<String> = conversations.mapTo(hashSetOf()) { it.conversationId }
}

/**
 * Pure validation: embeddings must reference messages that exist on the target and models that
 * are still configured; sources and conversations must reference existing rows because their
 * foreign keys are enforced. Dropped rows are never written, so a partial archive cannot poison
 * the index, and the projected counts are recomputed after the writes.
 */
internal fun planSemanticEmbeddingRestore(
    payload: SemanticEmbeddingArchivePayload,
    existingMessageIds: Set<String>,
    existingConversationIds: Set<String>,
    configuredModelIds: Set<String>,
): SemanticEmbeddingRestorePlan {
    val embeddings = payload.embeddings.filter {
        it.modelId in configuredModelIds && it.messageId in existingMessageIds
    }
    val models = embeddings.mapTo(hashSetOf()) { it.modelId }
    return SemanticEmbeddingRestorePlan(
        ledger = payload.ledger.filter { it.modelId in configuredModelIds && it.modelId in models },
        embeddings = embeddings,
        sources = payload.sources.filter {
            it.messageId in existingMessageIds && it.conversationId in existingConversationIds
        },
        conversations = payload.conversations.filter { it.conversationId in existingConversationIds },
        modelConversations = payload.modelConversations.filter {
            it.modelId in models && it.conversationId in existingConversationIds
        },
    )
}

/** Rejects a vector whose base64 bytes do not match its declared dimension before it reaches Room. */
internal fun SemanticEmbeddingEntry.toEntityOrNull(): EmbeddingEntity? {
    val bytes = runCatching { Base64.getDecoder().decode(vector) }.getOrNull() ?: return null
    if (bytes.isEmpty() || bytes.size.toLong() != dimension.toLong() * Float.SIZE_BYTES) return null
    return EmbeddingEntity(
        id = 0L,
        messageId = messageId,
        modelId = modelId,
        embedding = bytes,
        chunkText = chunkText,
        dimension = dimension,
        sourceFingerprint = sourceFingerprint,
        generation = generation,
    )
}

internal object NativeBackupEmbeddings {
    private const val BATCH_SIZE = 400
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun write(zip: ZipArchiveOutputStream, context: Context, advance: (Int) -> Unit) {
        val database = (context.applicationContext as AgoraApplication).requireContainer().database
        val payload = capture(database)
        zip.putArchiveEntry(ZipArchiveEntry(NativeBackupFormat.EMBEDDINGS_ENTRY))
        zip.write(json.encodeToString(payload).toByteArray())
        zip.closeArchiveEntry()
        advance(1)
    }

    internal suspend fun capture(database: ChatDatabase): SemanticEmbeddingArchivePayload {
        val archiveDao = database.semanticEmbeddingArchiveDao()
        val embeddings = database.chatDao().getAllEmbeddings()
        val modelIds = embeddings.mapTo(linkedSetOf()) { it.modelId }.toList()
        val messageIds = embeddings.mapTo(linkedSetOf()) { it.messageId }.toList()
        val ledger = if (modelIds.isEmpty()) {
            emptyList()
        } else {
            database.semanticIndexDao().getLedgers(modelIds)
        }
        val sources = messageIds.chunked(BATCH_SIZE).flatMap { archiveDao.getSourcesByMessageIds(it) }
        val conversationIds = sources.mapTo(linkedSetOf()) { it.conversationId }.toList()
        val conversations =
            conversationIds.chunked(BATCH_SIZE).flatMap { archiveDao.getSemanticConversationsByIds(it) }
        val conversationIdSet = conversationIds.toSet()
        val modelConversations = modelIds.chunked(BATCH_SIZE)
            .flatMap { archiveDao.getModelConversationsByModelIds(it) }
            .filter { it.conversationId in conversationIdSet }
        return SemanticEmbeddingArchivePayload(
            ledger = ledger.map {
                SemanticLedgerEntry(
                    modelId = it.modelId,
                    state = it.state,
                    sourceRevision = it.sourceRevision,
                    completedRevision = it.completedRevision,
                    reconcileRevision = it.reconcileRevision,
                    updatedAt = it.updatedAt,
                    generation = it.generation,
                )
            },
            embeddings = embeddings.map {
                SemanticEmbeddingEntry(
                    messageId = it.messageId,
                    modelId = it.modelId,
                    vector = Base64.getEncoder().encodeToString(it.embedding),
                    chunkText = it.chunkText,
                    dimension = it.dimension,
                    sourceFingerprint = it.sourceFingerprint,
                    generation = it.generation,
                )
            },
            sources = sources.map {
                SemanticSourceEntry(
                    messageId = it.messageId,
                    conversationId = it.conversationId,
                    eligible = it.eligible,
                    prefix = Base64.getEncoder().encodeToString(it.sourcePrefix),
                    sourceFingerprint = it.sourceFingerprint,
                    searchLength = it.searchLength,
                    historyEligible = it.historyEligible,
                )
            },
            conversations = conversations.map {
                SemanticConversationEntry(
                    conversationId = it.conversationId,
                    sourceRevision = it.sourceRevision,
                    eligibleCount = it.eligibleCount,
                    cacheEligible = it.cacheEligible,
                )
            },
            modelConversations = modelConversations.map {
                SemanticModelConversationEntry(
                    modelId = it.modelId,
                    conversationId = it.conversationId,
                    cachedCount = it.cachedCount,
                    indexedRevision = it.indexedRevision,
                )
            },
        )
    }

    internal fun parse(bytes: ByteArray): SemanticEmbeddingArchivePayload {
        val payload = json.decodeFromString<SemanticEmbeddingArchivePayload>(bytes.decodeToString())
        require(payload.version <= SemanticEmbeddingArchivePayload.CURRENT_PAYLOAD_VERSION) {
            "Unsupported semantic embedding payload version ${payload.version}"
        }
        return payload
    }

    /**
     * Restores the planned rows in one transaction. REPLACE first clears the archive's models and
     * conversations so replaced state cannot mix with surviving target rows. Projected counts are
     * recomputed after the writes, so rows dropped by validation never leave stale counters.
     */
    suspend fun restore(
        bytes: ByteArray,
        database: ChatDatabase,
        settingsManager: SettingsManager,
        strategy: DataImporter.ImportStrategy,
    ): Int {
        val payload = parse(bytes)
        val archiveDao = database.semanticEmbeddingArchiveDao()
        val existingMessageIds =
            (payload.embeddings.mapTo(hashSetOf()) { it.messageId } +
                payload.sources.mapTo(hashSetOf()) { it.messageId })
                .chunked(BATCH_SIZE)
                .flatMap { archiveDao.getExistingMessageIds(it) }
                .toSet()
        val existingConversationIds =
            (payload.conversations.mapTo(hashSetOf()) { it.conversationId } +
                payload.sources.mapTo(hashSetOf()) { it.conversationId })
                .chunked(BATCH_SIZE)
                .flatMap { archiveDao.getExistingConversationIds(it) }
                .toSet()
        val configuredModelIds = settingsManager.embeddingModels.first()
            .mapTo(hashSetOf()) { it.id }
        val plan = planSemanticEmbeddingRestore(
            payload, existingMessageIds, existingConversationIds, configuredModelIds,
        )
        val embeddings = plan.embeddings.mapNotNull { it.toEntityOrNull() }
        database.withTransaction {
            if (strategy == DataImporter.ImportStrategy.REPLACE) {
                plan.modelIds.chunked(BATCH_SIZE).forEach { archiveDao.deleteEmbeddingsForModels(it) }
                plan.modelIds.chunked(BATCH_SIZE).forEach { archiveDao.deleteModelConversationsForModels(it) }
                plan.conversationIds.chunked(BATCH_SIZE)
                    .forEach { archiveDao.deleteSourcesForConversations(it) }
                plan.conversationIds.chunked(BATCH_SIZE)
                    .forEach { archiveDao.deleteSemanticConversations(it) }
            }
            if (plan.ledger.isNotEmpty()) {
                plan.ledger.map {
                    SemanticIndexLedgerEntity(
                        modelId = it.modelId,
                        state = it.state,
                        sourceRevision = it.sourceRevision,
                        completedRevision = it.completedRevision,
                        reconcileRevision = it.reconcileRevision,
                        updatedAt = it.updatedAt,
                        generation = it.generation,
                    )
                }.chunked(BATCH_SIZE).forEach { archiveDao.upsertLedgerRows(it) }
            }
            if (plan.conversations.isNotEmpty()) {
                plan.conversations.map {
                    SemanticConversationEntity(
                        conversationId = it.conversationId,
                        sourceRevision = it.sourceRevision,
                        eligibleCount = it.eligibleCount,
                        cacheEligible = it.cacheEligible,
                    )
                }.chunked(BATCH_SIZE).forEach { archiveDao.upsertSemanticConversations(it) }
            }
            if (plan.sources.isNotEmpty()) {
                plan.sources.mapNotNull { entry ->
                    val prefix = runCatching { Base64.getDecoder().decode(entry.prefix) }
                        .getOrNull()
                        ?: return@mapNotNull null
                    SemanticSourceEntity(
                        messageId = entry.messageId,
                        conversationId = entry.conversationId,
                        eligible = entry.eligible,
                        sourcePrefix = prefix,
                        sourceFingerprint = entry.sourceFingerprint,
                        searchLength = entry.searchLength,
                        historyEligible = entry.historyEligible,
                    )
                }.chunked(BATCH_SIZE).forEach { archiveDao.upsertSources(it) }
            }
            if (plan.modelConversations.isNotEmpty()) {
                plan.modelConversations.map {
                    SemanticModelConversationEntity(
                        modelId = it.modelId,
                        conversationId = it.conversationId,
                        cachedCount = it.cachedCount,
                        indexedRevision = it.indexedRevision,
                    )
                }.chunked(BATCH_SIZE).forEach { archiveDao.upsertModelConversations(it) }
            }
            if (embeddings.isNotEmpty()) {
                embeddings.chunked(BATCH_SIZE).forEach { archiveDao.upsertEmbeddings(it) }
            }
            if (plan.modelIds.isNotEmpty() && plan.conversationIds.isNotEmpty()) {
                plan.modelIds.chunked(BATCH_SIZE).forEach { modelChunk ->
                    plan.conversationIds.chunked(BATCH_SIZE).forEach { conversationChunk ->
                        archiveDao.recomputeCachedCounts(modelChunk, conversationChunk)
                    }
                }
            }
            if (plan.conversationIds.isNotEmpty()) {
                plan.conversationIds.chunked(BATCH_SIZE)
                    .forEach { archiveDao.recomputeEligibleCounts(it) }
            }
        }
        return embeddings.size
    }
}