package com.mazen.linky

object LinkyConfig {
    const val APP_NAME = "Linky"
    const val BUILD_LANGUAGE = "Kotlin"
    const val VERSION = "1.0.0"
}

data class DownloadModel(
    val id: Int,
    val title: String,
    val url: String,
    val type: DownloadType
)

enum class DownloadType {
    VIDEO,
    AUDIO
}

enum class AppTheme {
    LIGHT,
    DARK,
    SYSTEM_DEFAULT
}

class LinkyHelper {
    fun getWelcomeMessage(): String {
        return "Welcome to Linky App"
    }
}