// The fixtures, through the generated Swift binding.
import Foundation

struct Case: Decodable { let name: String, text: String, seconds: Double, expected: String }

let file = URL(fileURLWithPath: CommandLine.arguments[1])
let cases = try JSONDecoder().decode([Case].self, from: Data(contentsOf: file))
for c in cases {
    let got = cleanTranscript(text: c.text, seconds: c.seconds)
    // Compare bytes: Swift's == treats differently composed accents as equal.
    guard Array(got.utf8) == Array(c.expected.utf8) else { fatalError("\(c.name): \(got)") }
}
print("swift: \(cases.count) cases agree")
