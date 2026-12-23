package com.simon.harmonichackernews.translation

import com.simon.harmonichackernews.network.CloudSummaryConfig
import com.simon.harmonichackernews.network.CloudSummaryEvent
import com.simon.harmonichackernews.network.CloudSummaryRepository
import com.simon.harmonichackernews.network.SummaryUseCase
import com.simon.harmonichackernews.platform.CommentTranslationResult
import com.simon.harmonichackernews.platform.CredentialIds
import com.simon.harmonichackernews.settings.AiSummaryMode
import com.simon.harmonichackernews.settings.AiSummaryPreferenceKeys
import com.simon.harmonichackernews.settings.AiSummarySettingsRepository
import com.simon.harmonichackernews.settings.TestCredentialStore
import com.simon.harmonichackernews.settings.TestKeyValueStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AiTranslationServiceTest {
    private class FakeRepository(
        private val delayMillis: Long = 0,
    ) : CloudSummaryRepository {
        var calls = 0
        var lastInput: String? = null

        override suspend fun fetchModelIds(baseUrl: String, apiKey: String): List<String> = emptyList()

        override suspend fun extractMainContent(url: String): String = ""

        override fun summarize(config: CloudSummaryConfig, text: String?): Flow<CloudSummaryEvent> = flow {
            calls++
            lastInput = text
            if (delayMillis > 0) delay(delayMillis)
            val input = Json.parseToJsonElement(text.orEmpty()) as JsonArray
            val translated = buildJsonArray {
                input.forEach { element ->
                    val value = (element as JsonPrimitive).content
                    add(JsonPrimitive(if (value.contains("Hello")) "Bonjour" else "Monde"))
                }
            }
            emit(CloudSummaryEvent.Success(translated.toString()))
        }
    }

    private fun service(repository: FakeRepository): Pair<AiTranslationService, AiSummarySettingsRepository> {
        val store = TestKeyValueStore(mapOf(
            AiSummaryPreferenceKeys.BASE_URL to "https://example.com/v1",
            AiSummaryPreferenceKeys.MODEL to "test-model",
            AiSummaryPreferenceKeys.ENABLED to true,
            AiSummaryPreferenceKeys.MODE to AiSummaryMode.CLOUD.storedValue,
        ))
        val credentials = TestCredentialStore(mapOf(CredentialIds.AI_SUMMARY_API_KEY to "key"))
        val settings = AiSummarySettingsRepository(store, credentials, emptyFlow())
        return AiTranslationService(settings, SummaryUseCase(repository), localEngine = null) to settings
    }

    @Test fun batchesHtmlSegmentsAndPreservesLinks() = runTest {
        val repository = FakeRepository()
        val (service, _) = service(repository)
        val result = assertIs<CommentTranslationResult.Translated>(
            service.translate("<p>Hello <a href=\"https://example.com\">world</a></p>", "fr"),
        )
        assertTrue("Bonjour" in result.html)
        assertTrue("Monde" in result.html)
        assertTrue("href=\"https://example.com\"" in result.html)
        assertEquals(1, repository.calls)
        assertTrue(repository.lastInput.orEmpty().contains("Hello"))
    }

    @Test fun cacheReusesResultsUntilContentLanguageOrModelChanges() = runTest {
        val repository = FakeRepository()
        val (service, settings) = service(repository)
        service.translate("<p>Hello</p>", "fr")
        service.translate("<p>Hello</p>", "fr")
        assertEquals(1, repository.calls)
        service.translate("<p>Hello</p>", "de")
        assertEquals(2, repository.calls)
        service.translateText("Hello", "fr")
        assertEquals(3, repository.calls)
        settings.setModel("another-model")
        service.translate("<p>Hello</p>", "fr")
        assertEquals(4, repository.calls)
    }

    @Test fun concurrentIdenticalRequestsShareOneCall() = runTest {
        val repository = FakeRepository(delayMillis = 20)
        val (service, _) = service(repository)
        val results = List(3) {
            async { service.translate("<p>Hello</p>", "fr") }
        }.awaitAll()
        assertTrue(results.all { it is CommentTranslationResult.Translated })
        assertEquals(1, repository.calls)
    }

    @Test fun disabledAiFeaturesExplainConfiguration() = runTest {
        val store = TestKeyValueStore(mapOf(
            AiSummaryPreferenceKeys.BASE_URL to "https://example.com/v1",
            AiSummaryPreferenceKeys.MODEL to "test-model",
            AiSummaryPreferenceKeys.ENABLED to false,
            AiSummaryPreferenceKeys.MODE to AiSummaryMode.CLOUD.storedValue,
        ))
        val settings = AiSummarySettingsRepository(
            store,
            TestCredentialStore(mapOf(CredentialIds.AI_SUMMARY_API_KEY to "key")),
            emptyFlow(),
        )
        val repository = FakeRepository()
        val service = AiTranslationService(settings, SummaryUseCase(repository), localEngine = null)
        val error = assertFailsWith<IllegalStateException> { service.translate("<p>Hello</p>", "fr") }
        assertTrue(error.message.orEmpty().contains("AI features"))
        assertEquals(0, repository.calls)
    }

    @Test fun parserAcceptsFencesAndSinglePlainResponse() {
        assertEquals(listOf("Bonjour", "Monde"), AiTranslationPrompt.parse("```json\n[\"Bonjour\",\"Monde\"]\n```", 2))
        assertEquals(listOf("Bonjour"), AiTranslationPrompt.parse("Bonjour", 1))
        assertFailsWith<IllegalStateException> { AiTranslationPrompt.parse("[\"Bonjour\"]", 2) }
    }
}
