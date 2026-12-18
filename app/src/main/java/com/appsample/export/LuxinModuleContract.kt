package com.appsample.export

/**
 * Shared intent protocol between Luxin (`io.github.d3tal.luxin`) and this add-on module.
 *
 * Host launches [ACTION_IMPORT_APPSAMPLE] with `startActivityForResult` (in-task, no NEW_TASK),
 * optionally passing [EXTRA_DARK_THEME] and [EXTRA_IMPORT_MODE].
 * On success this module returns `RESULT_OK` with a `FileProvider` `content://` URI in `Intent.data`
 * (and `ClipData`) plus `FLAG_GRANT_READ_URI_PERMISSION` and count metadata extras.
 */
object LuxinModuleContract {
    const val ACTION_IMPORT_APPSAMPLE = "io.github.d3tal.luxin.module.ACTION_IMPORT_APPSAMPLE"
    const val LEGACY_ACTION_EXPORT = "com.appsample.export.ACTION_EXPORT"

    const val PROTOCOL_VERSION = 1

    const val EXTRA_PROTOCOL_VERSION = "luxin.extra.PROTOCOL_VERSION"
    const val EXTRA_DARK_THEME = "luxin.extra.DARK_THEME"
    const val EXTRA_IMPORT_MODE = "luxin.extra.IMPORT_MODE"
    const val EXTRA_MARKER_COUNT = "luxin.extra.MARKER_COUNT"
    const val EXTRA_LABEL_COUNT = "luxin.extra.LABEL_COUNT"
    const val EXTRA_SOURCE_FORMAT = "luxin.extra.SOURCE_FORMAT"

    const val FORMAT_APPSAMPLE_COLLECTED = "appsample_collected"

    fun formatImportModeLabel(mode: String?): String? = when (mode?.uppercase()) {
        "MERGE" -> "Режим: слияние"
        "REPLACE" -> "Режим: замена"
        else -> null
    }

    fun isLuxinAction(action: String?): Boolean =
        action == ACTION_IMPORT_APPSAMPLE || action == LEGACY_ACTION_EXPORT
}
