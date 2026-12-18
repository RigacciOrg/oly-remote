// Checks TakeModeRules against the tables of 026_widgets-enabled (photo modes)
// and 032 (movie, by exposemovie), cell by cell. Plain JVM, see run.sh.
import org.rigacci.olyremote.camera.TakeModeRules

private fun table(text: String) =
    text.trimIndent().lines().map { l -> l.split("|").map { it.trim() }.filter { it.isNotEmpty() } }

fun main() {
    var failures = 0
    fun fail(msg: String) { failures++; println("  FAIL $msg") }
    var cells = 0

    // Copied from the specifications, independently of the app's tables.
    val photo = table("""
        |                 | P   | A   | S   | M   | iAuto   | ART   | Scene2  |
        | focalvalue      | no  | yes | no  | yes | no      | no    | no      |
        | isospeedvalue   | yes | yes | yes | yes | no      | yes   | no      |
        | shutspeedvalue  | no  | no  | yes | yes | no      | no    | no      |
        | wbvalue         | yes | yes | yes | yes | no      | yes   | no      |
        | expcomp         | yes | yes | yes | no  | no      | yes   | no      |
        | drivemode       | yes | yes | yes | yes | yes     | yes   | yes     |
        | tap-to-focus    | yes | yes | yes | yes | yes     | yes   | yes     |
        | tap-to-shot     | yes | yes | yes | yes | yes     | yes   | yes     |
    """)
    for (row in photo.drop(1)) {
        photo[0].forEachIndexed { i, mode ->
            cells++
            val want = row[i + 1] == "yes"
            if (TakeModeRules.isActive(mode, row[0]) != want) fail("${row[0]} in $mode: expected $want")
        }
        for (mode in listOf("Underwater", "-", "")) if (!TakeModeRules.isActive(mode, row[0])) fail("${row[0]} in unknown '$mode'")
    }

    // Movie: exposure controls by exposemovie; WB always; drive and touch never.
    val movie = table("""
        |                 | P     | A     | S     | M     |
        | isospeedvalue   | no    | no    | no    | yes   |
        | focalvalue      | no    | yes   | no    | yes   |
        | shutspeedvalue  | no    | no    | yes   | yes   |
        | expcomp         | yes   | yes   | yes   | no    |
    """)
    for (row in movie.drop(1)) {
        movie[0].forEachIndexed { i, em ->
            cells++
            val want = row[i + 1] == "yes"
            if (TakeModeRules.isActive("movie", row[0], em) != want) fail("movie/${row[0]} with exposemovie $em: expected $want")
        }
        for (em in listOf(null, "", "Auto")) if (TakeModeRules.isActive("movie", row[0], em)) fail("movie/${row[0]} without usable exposemovie ($em) must be off")
    }
    for (em in listOf("P", "M", null)) {
        if (!TakeModeRules.isActive("movie", "wbvalue", em)) fail("movie: WB must be on ($em)")
        for (c in listOf("drivemode", "tap-to-focus", "tap-to-shot")) if (TakeModeRules.isActive("movie", c, em)) fail("movie: $c must be off ($em)")
        if (!TakeModeRules.isActive("movie", "zoominfo", em)) fail("movie: zoom is not ruled by the table ($em)")
    }
    // A control not in the table (zoominfo) is never switched off by a photo takemode.
    for (mode in photo[0]) if (!TakeModeRules.isActive(mode, "zoominfo")) fail("zoominfo in $mode")
    println("  $cells cells checked")
    println(if (failures == 0) "ALL PASSED" else "$failures FAILED")
    if (failures != 0) System.exit(1)
}
