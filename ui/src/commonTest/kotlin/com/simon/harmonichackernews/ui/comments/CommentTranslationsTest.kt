package com.simon.harmonichackernews.ui.comments

import com.simon.harmonichackernews.platform.TranslationLanguages
import com.simon.harmonichackernews.platform.CommentTranslationService
import com.simon.harmonichackernews.platform.CommentTranslationResult
import com.simon.harmonichackernews.settings.CommentTranslationMode
import com.simon.harmonichackernews.settings.CommentTranslationPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CommentTranslationsTest {
    @Test fun hiddenOriginalOnlyAppliesToPendingAutomaticTranslations() {
        val automatic = CommentTranslationPreferences(enabled = true, mode = CommentTranslationMode.Automatic)
        assertEquals(false, automatic.waitingToShowTranslation(null))
        val hidden = automatic.copy(showOriginalWhileTranslating = false)
        assertEquals(true, hidden.waitingToShowTranslation(null))
        assertEquals(true, hidden.waitingToShowTranslation(TranslationDisplay(loading = true)))
        assertEquals(false, hidden.waitingToShowTranslation(TranslationDisplay(notice = "Language unavailable")))
        assertEquals(false, hidden.waitingToShowTranslation(TranslationDisplay(translated = "Bonjour", showOriginal = true)))
        for (mode in listOf(CommentTranslationMode.Button, CommentTranslationMode.Details)) {
            assertEquals(false, hidden.copy(mode = mode).waitingToShowTranslation(TranslationDisplay(loading = true)))
        }
        assertEquals(false, hidden.copy(enabled = false).waitingToShowTranslation(null))
    }

    @Test fun pendingDeliveryShowsNoticeAndResumesTheSameComment() = runTest {
        val installed = CompletableDeferred<Unit>()
        val translations = CommentTranslations()
        val key = TranslationKey(1, "Hello", "fr")
        val service = object : CommentTranslationService {
            override suspend fun languageOptions() = TranslationLanguages("fr", mapOf("fr" to "French"))
            override suspend fun prepare(onDownloading: () -> Unit) {
                onDownloading()
                installed.await()
            }
            override suspend fun translate(html: String, targetLanguage: String) =
                CommentTranslationResult.Translated("Bonjour")
        }
        val request = launch(start = CoroutineStart.UNDISPATCHED) { translations.toggle(key, service) }
        assertEquals("Downloading comment translation…", translations[key]?.notice)
        installed.complete(Unit)
        request.join()
        assertEquals("Bonjour", translations[key]?.visibleHtml)
        assertNull(translations[key]?.notice)
    }


    @Test fun postTitleAndBodyTranslateTogetherAndToggleBackToOriginal() = runTest {
        val translations = CommentTranslations()
        val titleKey = TranslationKey(7, "Hello title", "fr", plainText = true)
        val bodyKey = TranslationKey(7, "<p>Hello body</p>", "fr")
        var htmlCalls = 0
        var textCalls = 0
        val service = object : CommentTranslationService {
            override suspend fun languageOptions() = TranslationLanguages("fr", mapOf("fr" to "French"))
            override suspend fun translate(html: String, targetLanguage: String): CommentTranslationResult {
                htmlCalls++
                return CommentTranslationResult.Translated("<p>Bonjour corps</p>")
            }
            override suspend fun translateText(text: String, targetLanguage: String): CommentTranslationResult {
                textCalls++
                return CommentTranslationResult.Translated("Bonjour titre")
            }
        }
        translations.toggleAll(listOf(titleKey, bodyKey), service)
        assertEquals(1, textCalls)
        assertEquals(1, htmlCalls)
        assertEquals("Bonjour titre", translations[titleKey]?.visibleHtml)
        assertEquals("<p>Bonjour corps</p>", translations[bodyKey]?.visibleHtml)
        translations.toggleAll(listOf(titleKey, bodyKey), service)
        assertNull(translations[titleKey]?.visibleHtml)
        assertNull(translations[bodyKey]?.visibleHtml)
        translations.toggleAll(listOf(titleKey, bodyKey), service)
        assertEquals("Bonjour titre", translations[titleKey]?.visibleHtml)
        assertEquals("<p>Bonjour corps</p>", translations[bodyKey]?.visibleHtml)
        assertEquals(1, textCalls)
        assertEquals(1, htmlCalls)
    }

    @Test fun translationFailureShowsServiceMessage() = runTest {
        val translations = CommentTranslations()
        val key = TranslationKey(1, "Hello", "fr")
        val service = object : CommentTranslationService {
            override suspend fun languageOptions() = TranslationLanguages("fr", mapOf("fr" to "French"))
            override suspend fun translate(html: String, targetLanguage: String): CommentTranslationResult =
                throw IllegalStateException("Enable AI features in settings")
        }
        translations.toggle(key, service)
        assertEquals("Enable AI features in settings", translations[key]?.notice)
        assertEquals(true, translations[key]?.retry)
    }

    @Test fun rowAndDialogShareOneRequestAndKeepExplicitOriginal() = runTest {
        val translations = CommentTranslations()
        val key = TranslationKey(1, "Hello", "fr")
        val response = CompletableDeferred<Unit>()
        var calls = 0
        val service = object : CommentTranslationService {
            override suspend fun languageOptions() = TranslationLanguages("fr", mapOf("fr" to "French"))
            override suspend fun translate(html: String, targetLanguage: String): CommentTranslationResult {
                calls++
                response.await()
                return CommentTranslationResult.Translated("Bonjour")
            }
        }
        val interrupted = launch(start = CoroutineStart.UNDISPATCHED) { translations.toggle(key, service) }
        translations.toggle(key, service)
        assertEquals(1, calls)
        interrupted.cancelAndJoin()
        assertNull(translations[key])

        response.complete(Unit)
        translations.toggle(key, service)
        assertEquals("Bonjour", translations[key]?.visibleHtml)
        translations.toggle(key, service)
        assertEquals(true, translations[key]?.showOriginal)
        assertNull(translations[key]?.visibleHtml)
        assertNull(translations[key.copy(html = "Edited comment")])
        assertNull(translations[key.copy(language = "sv")])
        translations.toggle(key, service)
        assertEquals("Bonjour", translations[key]?.visibleHtml)
        assertEquals(2, calls)
    }
}
