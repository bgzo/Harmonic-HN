package com.simon.harmonichackernews.platform

import com.simon.harmonichackernews.utils.HtmlTextUtils

interface CommentTranslationService {
    val requiresGoogleAttribution: Boolean get() = false
    val aiPowered: Boolean get() = false
    suspend fun prepare(onDownloading: () -> Unit) {}
    suspend fun languageOptions(): TranslationLanguages
    suspend fun translate(html: String, targetLanguage: String): CommentTranslationResult

    suspend fun translateText(text: String, targetLanguage: String): CommentTranslationResult =
        when (val result = translate(text, targetLanguage)) {
            is CommentTranslationResult.Translated ->
                CommentTranslationResult.Translated(HtmlTextUtils.decodeEntities(result.html))
            else -> result
        }
}

data class TranslationLanguages(val defaultLanguage: String, val names: Map<String, String>)

sealed interface CommentTranslationResult {
    data class Translated(val html: String) : CommentTranslationResult
    data object SameLanguage : CommentTranslationResult
    data object Unsupported : CommentTranslationResult
}
