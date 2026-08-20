package com.haecksenwerk.nico.camera

/**
 * Registry of Nikon bodies NICO has been built and tested against.
 *
 * Device matching is by USB vendor id only (see usb_device_filter.xml), so *any* Nikon
 * body already triggers the app and goes through the same generic, capability-driven PTP
 * path.  This registry does not gate connection — it only supplies a clean display name
 * and the "recognised" flag shown in the debug panel.
 *
 * Nikon's own PTP model strings are inconsistent — the Z6 II reports "Z 6_2" while the
 * Z6 III reports "Z6_3" — so lookups are done on a case-insensitive, space-stripped key.
 * The "_2"/"_3" suffix denotes the mark number (II / III).
 */
object NikonModels {

    // key (uppercase, spaces removed) -> friendly display name
    private val KNOWN = linkedMapOf(
        "ZFC"   to "Nikon Z fc",
        "Z5"    to "Nikon Z5",
        "Z5_2"  to "Nikon Z5 II",
        "Z6"    to "Nikon Z6",
        "Z6_2"  to "Nikon Z6 II",
        "Z6_3"  to "Nikon Z6 III",
        "Z7"    to "Nikon Z7",
        "Z7_2"  to "Nikon Z7 II",
        "Z8"    to "Nikon Z8",
        "Z9"    to "Nikon Z9",
        "Z30"   to "Nikon Z30",
        "Z50"   to "Nikon Z50",
        "Z50_2" to "Nikon Z50 II",
        "ZF"    to "Nikon Zf",
    )

    private fun key(model: String) = model.trim().uppercase().replace(" ", "")

    /** True if [model] is an explicitly listed, known-supported body. */
    fun isKnown(model: String): Boolean = KNOWN.containsKey(key(model))

    /**
     * Human-readable name for [model].  Falls back to a generated name for unlisted Z
     * bodies (e.g. "Z6_4" → "Nikon Z6 IV") and finally to the raw string, so future
     * models still display sensibly without a code change.
     */
    fun friendlyName(model: String): String {
        if (model.isBlank()) return ""
        val k = key(model)
        KNOWN[k]?.let { return it }
        // Generic "Z<number>[_<mark>]" fallback, e.g. "Z6_4" -> "Nikon Z6 IV".
        Regex("^Z(\\d+)(?:_(\\d+))?$").find(k)?.let { m ->
            val num = m.groupValues[1]
            val mark = when (m.groupValues[2]) {
                "", "1" -> ""
                "2" -> " II"
                "3" -> " III"
                "4" -> " IV"
                "5" -> " V"
                else -> " Mk${m.groupValues[2]}"
            }
            return "Nikon Z$num$mark"
        }
        return "Nikon ${model.trim()}"
    }
}
