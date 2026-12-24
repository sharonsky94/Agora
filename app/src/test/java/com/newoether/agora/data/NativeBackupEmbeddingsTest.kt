package com.newoether.agora.data

import java.util.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NativeBackupEmbeddingsTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val vector = Base64.getEncoder().encodeToString(
        byteArrayOf(0, 0, 128, 63, 0, 0, 0, 64),
    )

    private fun payload() = SemanticEmbeddingArchivePayload(
        ledger = listOf(SemanticLedgerEntry("model-1", "CURRENT", 3, 3, 1, 100L, 2)),
        embeddings = listOf(
            SemanticEmbeddingEntry("msg-1", "model-1", vector, "chunk one", 2, "fp-1", 2),
            SemanticEmbeddingEntry("msg-x", "model-1", vector, "orphan", 2, null, 2),
            SemanticEmbeddingEntry("msg-2", "model-gone", vector, "unconfigured", 2, null, 0),
        ),
        sources = listOf(
            SemanticSourceEntry("msg-1", "conv-1", true, vector, "fp-1", 8, true),
            SemanticSourceEntry("msg-x", "conv-1", true, vector, null, 5, true),
            SemanticSourceEntry("msg-3", "conv-gone", false, vector, null, 5, false),
        ),
        conversations = listOf(
            SemanticConversationEntry("conv-1", 3, 1, true),
            SemanticConversationEntry("conv-gone", 1, 1, true),
        ),
        modelConversations = listOf(
            SemanticModelConversationEntry("model-1", "conv-1", 1, 3),
            SemanticModelConversationEntry("model-gone", "conv-1", 4, 3),
        ),
    )

    @Test
    fun payloadRoundTripPreservesVectorsAndMetadata() {
        val decoded = NativeBackupEmbeddings.parse(json.encodeToString(payload()).encodeToByteArray())
        assertEquals(payload(), decoded)
    }

    @Test(expected = IllegalArgumentException::class)
    fun parseRejectsNewerPayloadVersions() {
        NativeBackupEmbeddings.parse("""{"version":99}""".encodeToByteArray())
    }

    @Test
    fun planDropsRowsReferencingMissingMessagesModelsOrConversations() {
        val plan = planSemanticEmbeddingRestore(
            payload(),
            existingMessageIds = setOf("msg-1"),
            existingConversationIds = setOf("conv-1"),
            configuredModelIds = setOf("model-1"),
        )
        assertEquals(listOf("msg-1"), plan.embeddings.map { it.messageId })
        assertEquals(setOf("model-1"), plan.modelIds)
        assertEquals(listOf("msg-1"), plan.sources.map { it.messageId })
        assertEquals(listOf("conv-1"), plan.conversations.map { it.conversationId })
        assertEquals(
            listOf(SemanticModelConversationEntry("model-1", "conv-1", 1, 3)),
            plan.modelConversations,
        )
    }

    @Test
    fun planKeepsEverythingWhenTheTargetAlreadyHasTheFullState() {
        val plan = planSemanticEmbeddingRestore(
            payload(),
            existingMessageIds = setOf("msg-1", "msg-x", "msg-2", "msg-3"),
            existingConversationIds = setOf("conv-1", "conv-gone"),
            configuredModelIds = setOf("model-1", "model-gone"),
        )
        assertEquals(payload().embeddings, plan.embeddings)
        assertEquals(payload().ledger, plan.ledger)
        assertEquals(payload().sources, plan.sources)
        assertEquals(payload().modelConversations, plan.modelConversations)
    }

    @Test
    fun entityValidationRejectsShapeMismatchAndCorruptBase64() {
        val entry = SemanticEmbeddingEntry("msg-1", "model-1", vector, "chunk", 2, "fp-1", 2)
        val entity = entry.toEntityOrNull()
        assertNotNull(entity)
        assertEquals(8, entity?.embedding?.size)
        assertEquals(2, entity?.dimension)
        assertNull(entry.copy(dimension = 3).toEntityOrNull())
        assertNull(entry.copy(vector = "not-base64!!").toEntityOrNull())
        assertNull(entry.copy(vector = "").toEntityOrNull())
    }
}