package app.fit100companion.importer

import app.fit100companion.model.SportKind

/** Reads a sport from the words a file uses for it. */
internal object SportNames {

    /**
     * The sport a file names in its type (as this app's own GPX export writes it, the TCX `Sport`,
     * or common words such as "running") or, failing that, in its name, as Decathlon names its
     * exports ("Laufen im Freien"). One that names none stays [SportKind.UNKNOWN], which hides no curve.
     */
    fun of(type: String?, name: String?): SportKind {
        type?.trim()?.uppercase()?.let { code -> SportKind.entries.firstOrNull { it.name == code && it != SportKind.UNKNOWN } }?.let { return it }
        return listOfNotNull(type, name).firstNotNullOfOrNull(::inWords) ?: SportKind.UNKNOWN
    }

    private fun inWords(text: String): SportKind? {
        val words = text.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        fun any(vararg stems: String) = words.any { word -> stems.any { word.startsWith(it) } }
        return when {
            any("treadmill", "laufband", "tapis") -> SportKind.TREADMILL
            any("run", "lauf", "jog", "course", "corsa", "correr", "carrera", "hardloop") -> SportKind.OUTDOOR_RUNNING
            any("hik", "wander", "randonn", "trek", "escurs", "senderis") -> SportKind.HIKING
            any("walk", "geh", "spazier", "marche", "cammin", "camin", "wandel") -> SportKind.OUTDOOR_WALKING
            any("cycl", "bike", "biking", "ride", "rad", "velo", "vélo", "cicl", "fiets") -> SportKind.OUTDOOR_CYCLING
            else -> null
        }
    }
}
