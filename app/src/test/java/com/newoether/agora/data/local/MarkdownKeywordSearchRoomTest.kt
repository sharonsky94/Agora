package com.newoether.agora.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.repository.searchConversationMessages
import com.newoether.agora.model.Participant
import com.newoether.agora.model.RunStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MarkdownKeywordSearchRoomTest {
    private lateinit var database: ChatDatabase
    private lateinit var dao: ChatDao

    @Before fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(), ChatDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = database.chatDao()
        owner("root", "Conversation title")
        owner("child", "Conversation title", parent = "root")
    }

    @After fun tearDown() = database.close()

    @Test fun findsRenderedPhraseAcrossBoldMarkers() = runBlocking {
        // Raw text has "**" between the query words, so the raw LIKE path misses it; only the
        // normalized comparison can find it.
        add("body", "проверил: она **уже содержит** актуальные данные", 1)
        assertEquals(listOf("body"), search("она уже содержит"))
    }

    @Test fun findsPhraseAcrossLineBreaksAndCodeFences() = runBlocking {
        add("body", "already\n```\ncontains actual data", 1)
        assertEquals(listOf("body"), search("already contains actual data"))
    }

    @Test fun hiddenRowsNeverMatchThroughNormalizedPath() = runBlocking {
        add("visible", "she **already** contains the data", 1)
        add("child-message", "she **already** contains the data", 100, owner = "child")
        assertEquals(listOf("visible"), search("already contains"))
    }

    private suspend fun search(query: String, limit: Int = 30) =
        searchConversationMessages(dao, query, limit).map { it.id }

    private suspend fun owner(id: String, title: String, parent: String? = null, task: String? = null) {
        dao.upsertConversation(ChatEntity(id, title, parentConversationId = parent, taskId = task))
        dao.upsertRun(RunEntity(id = "$id-run", conversationId = id, parentRunId = null,
            status = RunStatus.COMPLETED, activeSlot = null, startedAt = 0, lastCheckpointAt = 0,
            endedAt = 0, endReason = com.newoether.agora.model.RunEndReason.MODEL_COMPLETED))
    }

    private suspend fun add(id: String, text: String, time: Long, owner: String = "root",
        participant: Participant = Participant.MODEL) {
        dao.insertMessage(MessageEntity(id = id, conversationId = owner, text = text,
            participant = participant, timestamp = time, runId = "$owner-run", toolCallJson = null))
    }
}