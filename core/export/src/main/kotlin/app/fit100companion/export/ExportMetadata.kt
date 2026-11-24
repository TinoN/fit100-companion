package app.fit100companion.export

/** Identifies this app inside exported files. */
data class ExportMetadata(
    val creatorName: String = "Fit100 Companion",
    val appVersion: String = "1.0.0",
)
