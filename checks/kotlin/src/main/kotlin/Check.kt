import groovy.json.JsonSlurper
import java.io.File
import uniffi.voicepad_core.cleanTranscript

/** The fixtures, through the generated Kotlin binding. */
fun main(args: Array<String>) {
    @Suppress("UNCHECKED_CAST")
    val cases = JsonSlurper().parse(File(args[0])) as List<Map<String, Any>>
    for (c in cases) {
        val got = cleanTranscript(c["text"] as String, (c["seconds"] as Number).toDouble())
        check(got == c["expected"]) { "${c["name"]}: $got" }
    }
    println("kotlin: ${cases.size} cases agree")
}
