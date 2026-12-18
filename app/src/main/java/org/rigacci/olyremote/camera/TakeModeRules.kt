package org.rigacci.olyremote.camera

/**
 * Which controls are active in each takemode (026_widgets-enabled, 032 for movie).
 * The tables can only switch a control off: a widget is usable only if the camera
 * lets it be set too, and only in Live View. A photo takemode not in the table
 * (or none reported) leaves every control active.
 *
 * Movie mode has its own rules: the exposure controls follow [MOVIE_TABLE],
 * keyed by the camera's exposemovie (P/A/S/M, the movie counterpart of takemode);
 * WB is always active; drive mode and the touch modes never are. Without a
 * usable exposemovie only WB is active.
 *
 * Controls are named by their API property, plus [TAP_TO_FOCUS] and [TAP_TO_SHOT].
 * Pure Kotlin, no Android dependencies (tested on the JVM).
 */
object TakeModeRules {
    const val TAP_TO_FOCUS = "tap-to-focus"
    const val TAP_TO_SHOT = "tap-to-shot"
    const val MOVIE = "movie"

    private val MODES = listOf("P", "A", "S", "M", "iAuto", "ART", "Scene2")

    // Same layout as the specification, one row per control.
    private val TABLE = mapOf(
        //                         P    A    S    M    iAuto ART  Scene2
        "focalvalue"     to "no   yes  no   yes  no    no   no",
        "isospeedvalue"  to "yes  yes  yes  yes  no    yes  no",
        "shutspeedvalue" to "no   no   yes  yes  no    no   no",
        "wbvalue"        to "yes  yes  yes  yes  no    yes  no",
        "expcomp"        to "yes  yes  yes  no   no    yes  no",
        "drivemode"      to "yes  yes  yes  yes  yes   yes  yes",
        TAP_TO_FOCUS     to "yes  yes  yes  yes  yes   yes  yes",
        TAP_TO_SHOT      to "yes  yes  yes  yes  yes   yes  yes",
    )

    private val MOVIE_MODES = listOf("P", "A", "S", "M")

    /** takemode "movie", by exposemovie (032). */
    private val MOVIE_TABLE = mapOf(
        //                         P    A    S    M
        "isospeedvalue"  to "no   no   no   yes",
        "focalvalue"     to "no   yes  no   yes",
        "shutspeedvalue" to "no   no   yes  yes",
        "expcomp"        to "yes  yes  yes  no",
    )

    /** In movie mode: always active / never active, whatever exposemovie says. */
    private const val MOVIE_ALWAYS = "wbvalue"
    private val MOVIE_NEVER = setOf("drivemode", TAP_TO_FOCUS, TAP_TO_SHOT)

    /** control -> the modes where it is inactive. */
    private fun inactive(table: Map<String, String>, modes: List<String>): Map<String, Set<String>> =
        table.mapValues { (control, row) ->
            val cells = row.trim().split(Regex("\\s+"))
            require(cells.size == modes.size) { "TakeModeRules: row $control has ${cells.size} cells" }
            modes.filterIndexed { i, _ -> cells[i] == "no" }.toSet()
        }

    private val INACTIVE = inactive(TABLE, MODES)
    private val MOVIE_INACTIVE = inactive(MOVIE_TABLE, MOVIE_MODES)

    /**
     * True if [control] (an API property name, or TAP_TO_*) is active in
     * [takeMode]; in movie mode [exposeMovie] (the desclist's exposemovie) decides.
     */
    fun isActive(takeMode: String, control: String, exposeMovie: String? = null): Boolean {
        if (takeMode != MOVIE) return takeMode !in (INACTIVE[control] ?: emptySet())
        if (control == MOVIE_ALWAYS) return true
        if (control in MOVIE_NEVER) return false
        val inactiveIn = MOVIE_INACTIVE[control] ?: return true      // not an exposure control (zoom)
        // No usable exposemovie: the exposure controls are off.
        if (exposeMovie == null || exposeMovie !in MOVIE_MODES) return false
        return exposeMovie !in inactiveIn
    }
}
