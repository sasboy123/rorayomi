package eu.kanade.tachiyomi.animesource.model

/**
 * SY-specific file
 */
data class AnimeFilterList(val list: List<AnimeFilter<*>>) : List<AnimeFilter<*>> by list {

    constructor(vararg fs: AnimeFilter<*>) : this(if (fs.isNotEmpty()) fs.asList() else emptyList())

    override fun equals(other: Any?): Boolean {
        return when (other) {
            is AnimeFilterList -> list == other.list
            else -> false
        }
    }

    override fun hashCode(): Int = list.hashCode()
}
