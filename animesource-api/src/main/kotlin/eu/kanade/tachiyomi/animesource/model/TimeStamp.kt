package eu.kanade.tachiyomi.animesource.model

/**
 * SY-specific file
 */
enum class TimeStampType {
    Opening,
    Ending,
    Recap,
    MixedOpening,
    MixedEnding,
    Other,
}

/**
 * SY-specific file
 */
data class TimeStamp(
    val startTime: Double,
    val endTime: Double,
    val name: String,
    val type: TimeStampType = TimeStampType.Other,
)
