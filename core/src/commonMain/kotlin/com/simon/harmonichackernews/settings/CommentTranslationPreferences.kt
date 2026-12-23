package com.simon.harmonichackernews.settings

enum class CommentTranslationMode(val label: String, val description: String) {
    Automatic("Automatic", "Translate visible comments and prepare the next reply or sibling thread."),
    Button("Button", "Tap the translation icon in the comment header."),
    Details("In dialog", "Long press the preview to translate it in the comment dialog."),
}

enum class CommentTranslationProvider(val label: String, val description: String) {
    OnDevice("On-device", "Uses downloaded system translation models. No text leaves this device."),
    Ai("AI", "Uses the model configured in AI features. Text is sent to the AI provider."),
}

data class CommentTranslationPreferences(
    val enabled: Boolean = false,
    val mode: CommentTranslationMode = CommentTranslationMode.Button,
    val provider: CommentTranslationProvider = CommentTranslationProvider.OnDevice,
    val translatePosts: Boolean = true,
    val language: String = "",
    val showOriginalWhileTranslating: Boolean = true,
)
