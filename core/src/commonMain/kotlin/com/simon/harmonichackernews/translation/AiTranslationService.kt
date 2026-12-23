package com.simon.harmonichackernews.translation

import com.simon.harmonichackernews.network.CloudSummaryConfig
import com.simon.harmonichackernews.network.CloudSummaryEvent
import com.simon.harmonichackernews.network.SummaryUseCase
import com.simon.harmonichackernews.platform.CommentTranslationResult
import com.simon.harmonichackernews.platform.CommentTranslationService
import com.simon.harmonichackernews.platform.LocalSummaryEngine
import com.simon.harmonichackernews.platform.SummaryRequest
import com.simon.harmonichackernews.platform.TranslationLanguages
import com.simon.harmonichackernews.settings.AiSummaryMode
import com.simon.harmonichackernews.settings.AiSummarySettingsRepository
import com.simon.harmonichackernews.settings.AiSummarySettingsSnapshot
import com.simon.harmonichackernews.summary.StorySummaryEvent
import com.simon.harmonichackernews.utils.TranslatableComment
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * AI-backed translation using the same configured cloud or local model as summaries.
 * A single mutex serializes requests and shares an LRU cache so scrolling and reopening
 * threads do not resend the same text.
 */
class AiTranslationService(
    private val settings: AiSummarySettingsRepository,
    private val summaries: SummaryUseCase,
    private val localEngine: LocalSummaryEngine?,
    private val localReady: () -> Boolean = { localEngine?.isReady() == true },
    private val localModelId: () -> String? = { null },
    private val fallbackLanguages: (suspend () -> TranslationLanguages)? = null,
) : CommentTranslationService {
    override val aiPowered: Boolean = true

    private enum class Kind { Html, Text }

    private data class CacheKey(
        val kind: Kind,
        val content: String,
        val language: String,
        val configuration: String,
    )

    private val mutex = Mutex()
    private val cache = LinkedHashMap<CacheKey, CommentTranslationResult>()

    override suspend fun languageOptions(): TranslationLanguages {
        val fallback = fallbackLanguages?.invoke()?.takeIf { it.names.isNotEmpty() }
            ?: return AiTranslationLanguages.default
        val names = AiTranslationLanguages.names + fallback.names
        val default = fallback.defaultLanguage.takeIf { it in names }
            ?: AiTranslationLanguages.default.defaultLanguage
        return TranslationLanguages(default, names)
    }

    override suspend fun translate(html: String, targetLanguage: String): CommentTranslationResult =
        translateCached(Kind.Html, html, targetLanguage)

    override suspend fun translateText(text: String, targetLanguage: String): CommentTranslationResult =
        translateCached(Kind.Text, text, targetLanguage)

    private suspend fun translateCached(
        kind: Kind,
        content: String,
        targetLanguage: String,
    ): CommentTranslationResult = mutex.withLock {
        if (content.isBlank()) return@withLock CommentTranslationResult.Unsupported
        val snapshot = settings.awaitSnapshot()
        if (!snapshot.enabled(localReady())) {
            throw IllegalStateException("Enable AI features and choose a model in AI settings to translate.")
        }
        val key = CacheKey(kind, content, targetLanguage, configurationKey(snapshot))
        cache.remove(key)?.let { cached ->
            cache[key] = cached
            return@withLock cached
        }
        val result = when (kind) {
            Kind.Html -> {
                val document = TranslatableComment(content)
                val segments = document.segments
                if (segments.isEmpty()) {
                    CommentTranslationResult.Unsupported
                } else {
                    val replacements = translateSegments(segments, targetLanguage, snapshot).iterator()
                    CommentTranslationResult.Translated(document.translate { replacements.next() })
                }
            }
            Kind.Text -> {
                val translated = translateSegments(listOf(content.trim()), targetLanguage, snapshot).single()
                CommentTranslationResult.Translated(translated)
            }
        }
        cache[key] = result
        if (cache.size > MAX_CACHE_ENTRIES) {
            val oldest = cache.keys.iterator().next()
            cache.remove(oldest)
        }
        result
    }

    private fun configurationKey(snapshot: AiSummarySettingsSnapshot): String = listOf(
        snapshot.mode.storedValue,
        snapshot.baseUrl,
        snapshot.model,
        localModelId().orEmpty(),
    ).joinToString("|")

    private suspend fun translateSegments(
        segments: List<String>,
        targetLanguage: String,
        snapshot: AiSummarySettingsSnapshot,
    ): List<String> {
        val languageName = languageOptions().names[targetLanguage] ?: targetLanguage
        val prompt = AiTranslationPrompt.system(languageName, targetLanguage)
        val result = mutableListOf<String>()
        for (chunk in AiTranslationPrompt.chunks(segments)) {
            val response = translateOnce(prompt, AiTranslationPrompt.input(chunk), snapshot)
            result += AiTranslationPrompt.parse(response, chunk.size)
        }
        return result
    }

    private suspend fun translateOnce(
        prompt: String,
        input: String,
        snapshot: AiSummarySettingsSnapshot,
    ): String = when (snapshot.mode) {
        AiSummaryMode.CLOUD -> {
            var result: String? = null
            summaries.summarizeText(
                CloudSummaryConfig(
                    baseUrl = snapshot.baseUrl,
                    apiKey = snapshot.apiKey,
                    model = snapshot.model,
                    systemPrompt = prompt,
                    streamResponses = false,
                ),
                input,
            ).collect { event ->
                if (event is CloudSummaryEvent.Success) result = event.summary
            }
            result?.takeIf(String::isNotBlank)
                ?: throw IllegalStateException("The AI model returned no translation.")
        }
        AiSummaryMode.LOCAL -> {
            val engine = localEngine
                ?: throw IllegalStateException("Local AI is unavailable on this device.")
            var result: String? = null
            engine.summarizeEvents(
                SummaryRequest(
                    text = input,
                    prompt = prompt,
                    streamResponses = false,
                    preserveInput = true,
                ),
            ).collect { event ->
                when (event) {
                    is StorySummaryEvent.Success -> result = event.text
                    is StorySummaryEvent.Failure -> throw IllegalStateException(event.message)
                    else -> Unit
                }
            }
            result?.takeIf(String::isNotBlank)
                ?: throw IllegalStateException("The local AI model returned no translation.")
        }
    }

    private companion object {
        const val MAX_CACHE_ENTRIES = 128
    }
}
