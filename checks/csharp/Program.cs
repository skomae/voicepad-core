using System.Text.Json;
using uniffi.voicepad_core;

var cases = JsonDocument.Parse(File.ReadAllText(args[0])).RootElement;
int bad = 0, count = 0;
foreach (var c in cases.EnumerateArray())
{
    count++;
    var got = VoicepadCoreMethods.CleanTranscript(c.GetProperty("text").GetString()!, c.GetProperty("seconds").GetDouble());
    if (string.Equals(got, c.GetProperty("expected").GetString(), StringComparison.Ordinal)) continue;
    bad++;
    Console.WriteLine($"C# differs: {c.GetProperty("name").GetString()}");
}
Console.WriteLine($"C#: {count - bad} of {count} agree");
return bad == 0 && count > 0 ? 0 : 1;
