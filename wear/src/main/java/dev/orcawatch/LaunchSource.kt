package dev.orcawatch

/** How the app was opened. Assistant launches start listening straight away. */
enum class LaunchSource(val label: String, val startsListening: Boolean) {
    ASSIST("Assistant button", true),
    VOICE_COMMAND("Voice command", true),
    APP_ICON("App icon", false),
    ;

    companion object {
        fun fromAction(action: String?): LaunchSource =
            when (action) {
                "android.intent.action.ASSIST" -> ASSIST
                "android.intent.action.VOICE_COMMAND" -> VOICE_COMMAND
                else -> APP_ICON
            }
    }
}
