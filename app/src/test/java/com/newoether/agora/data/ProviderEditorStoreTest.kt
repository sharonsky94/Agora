package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.newoether.agora.util.SecretCrypto
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Contract for the explicit-save Provider editor store, focused on the undecryptable
 * key-blob path: data restored from another installation (for example via a backup tool)
 * can leave [API_KEYS_JSON] permanently unreadable because Android Keystore keys die
 * with an uninstall. Saves must then report [ProviderEditorCommitResult.KEYS_UNREADABLE]
 * instead of the generic FAILED, and [ProviderEditorStore.discardUnreadableKeys] must be
 * the explicit escape hatch that unblocks editing again.
 */
class ProviderEditorStoreTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun mockCrypto() {
        mockkObject(SecretCrypto)
        every { SecretCrypto.encrypt(any()) } answers { firstArg<String>() }
        every { SecretCrypto.decrypt(any()) } answers {
            val stored = firstArg<String>()
            // Mirrors the real fail-safe path: an envelope written under a Keystore key
            // that no longer exists decrypts to an empty string instead of throwing.
            if (stored.startsWith("enc:v1:")) "" else stored
        }
    }

    @After
    fun unmockCrypto() {
        unmockkObject(SecretCrypto)
    }

    @Test
    fun commitReportsKeysUnreadableWhenStoredKeysCannotBeDecrypted() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val store = newStore(dataStore)
        dataStore.seed {
            this[CUSTOM_PROVIDERS_JSON] = json.encodeToString(listOf(CustomProviderConfig(name = "Relay")))
            this[API_KEYS_JSON] = "enc:v1:deadbeef"
        }
        val result = store.commit("Relay", draft("Relay", keys = listOf(key("k1"))))
        assertEquals(ProviderEditorCommitResult.KEYS_UNREADABLE, result)
        // The dead envelope stays intact until the user explicitly confirms a reset.
        assertEquals("enc:v1:deadbeef", dataStore.data.first()[API_KEYS_JSON])
    }

    @Test
    fun createReportsKeysUnreadableWhenStoredKeysCannotBeDecrypted() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val store = newStore(dataStore)
        dataStore.seed { this[API_KEYS_JSON] = "enc:v1:deadbeef" }
        val result = store.create(draft("Fresh", keys = listOf(key("k1"))))
        assertEquals(ProviderEditorCommitResult.KEYS_UNREADABLE, result)
    }

    @Test
    fun discardUnreadableKeysRemovesBlobAndMarkers() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val store = newStore(dataStore)
        dataStore.seed {
            this[API_KEYS_JSON] = "enc:v1:deadbeef"
            this[ACTIVE_API_KEY_IDS_JSON] = json.encodeToString(mapOf("Relay" to "k1"))
        }
        store.discardUnreadableKeys()
        val prefs = dataStore.data.first()
        assertNull(prefs[API_KEYS_JSON])
        assertNull(prefs[ACTIVE_API_KEY_IDS_JSON])
    }

    @Test
    fun commitSucceedsAfterDiscardingUnreadableKeys() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val store = newStore(dataStore)
        dataStore.seed {
            this[CUSTOM_PROVIDERS_JSON] = json.encodeToString(listOf(CustomProviderConfig(name = "Relay")))
            this[API_KEYS_JSON] = "enc:v1:deadbeef"
        }
        store.discardUnreadableKeys()
        val entry = key("k1")
        val result = store.commit("Relay", draft("Relay", keys = listOf(entry)))
        assertEquals(ProviderEditorCommitResult.SAVED, result)
        assertEquals(
            json.encodeToString(listOf(entry.copy(provider = "Relay"))),
            dataStore.data.first()[API_KEYS_JSON],
        )
    }

    @Test
    fun createSucceedsAfterDiscardingUnreadableKeys() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val store = newStore(dataStore)
        dataStore.seed { this[API_KEYS_JSON] = "enc:v1:deadbeef" }
        store.discardUnreadableKeys()
        val entry = key("k1")
        val result = store.create(draft("Fresh", keys = listOf(entry)))
        assertEquals(ProviderEditorCommitResult.SAVED, result)
        val customs = json.decodeFromString<List<CustomProviderConfig>>(
            dataStore.data.first()[CUSTOM_PROVIDERS_JSON] ?: "[]",
        )
        assertEquals(listOf("Fresh"), customs.map { it.name })
        assertEquals(
            json.encodeToString(listOf(entry.copy(provider = "Fresh"))),
            dataStore.data.first()[API_KEYS_JSON],
        )
    }

    @Test
    fun commitStillSavesWhenStoredKeysAreReadable() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val store = newStore(dataStore)
        val oldKey = ApiKeyEntry(id = "old", name = "Old", key = "sk-old", provider = "Relay")
        dataStore.seed {
            this[CUSTOM_PROVIDERS_JSON] = json.encodeToString(listOf(CustomProviderConfig(name = "Relay")))
            this[API_KEYS_JSON] = json.encodeToString(listOf(oldKey))
        }
        val entry = key("new")
        val result = store.commit("Relay", draft("Relay", keys = listOf(entry)))
        assertEquals(ProviderEditorCommitResult.SAVED, result)
        // The draft list replaces the readable stored list for this Provider.
        assertEquals(
            json.encodeToString(listOf(entry.copy(provider = "Relay"))),
            dataStore.data.first()[API_KEYS_JSON],
        )
    }

    private fun key(id: String) =
        ApiKeyEntry(id = id, name = "Key $id", key = "sk-$id", provider = "Relay")

    private fun draft(
        name: String,
        keys: List<ApiKeyEntry> = emptyList(),
    ) = ProviderEditorDraft(
        name = name,
        baseUrl = "https://relay.example",
        protocol = CustomEndpointProtocol.OPENAI,
        responsesApiEnabled = false,
        cacheEnabled = true,
        cacheTtl = "1h",
        apiKeys = keys,
        activeKeyId = keys.firstOrNull()?.id,
    )

    private fun newStore(dataStore: DataStore<Preferences>) =
        ProviderEditorStore(dataStore, json, ProviderListStore(dataStore, json))

    private suspend fun DataStore<Preferences>.seed(block: MutablePreferences.() -> Unit) {
        updateData { current -> current.toMutablePreferences().apply(block) }
    }

    private class InMemoryPreferencesDataStore(
        initial: Preferences = emptyPreferences(),
    ) : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(initial)

        override val data: Flow<Preferences> = state

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences = mutex.withLock {
            transform(state.value).also { state.value = it }
        }
    }
}