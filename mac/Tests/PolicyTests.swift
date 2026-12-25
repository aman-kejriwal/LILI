import Foundation

@main enum PolicyTests {
    static func main() {
        let shots = "/tmp/shots"
        var failed = 0
        func check(_ expected: Bool, _ command: String) {
            if Policy.isSafe(tool: "Bash", input: ["command": command], shotFolder: shots) != expected {
                failed += 1; print("FAIL expected \(expected ? "run" : "ask"): \(command)")
            }
        }
        for c in ["lilyctl open 'Safari' && lilyctl key cmd+t", "lilyctl type 'it costs $5; rm -rf /'", "lilyctl type \"say \\\"hi\\\"\"",
                  "open -a Safari https://example.com", "open 'https://x.com/?q=a&b=c'", "ls ~/Desktop | lilyctl wait 1",
                  "pmset -g batt", "date +%H:%M", "lilyctl type 'don'\\''t'"] { check(true, c) }
        for c in ["rm -rf ~/x", "lilyctl ui; rm x", "lilyctl ui && rm x", "lilyctl ui | sh", "lilyctl ui\nrm x", "lilyctl ui & rm x",
                  "echo $(rm x)", "echo \"$(rm x)\"", "echo `rm x`", "echo x > ~/.zshrc", "PATH=/tmp lilyctl ui",
                  "/tmp/lilyctl ui", "open ~/evil.command", "open -a Terminal ~/evil.command", "open -a /tmp/Evil.app",
                  "open file:///tmp/x.command", "lilyctl press 'Send' --confirmed", "lilyctl press Send '--confirmed'",
                  "lilyctl press Send --conf\"irmed\"", "pmset sleepnow", "osascript -e 'beep'", "ls <(rm x)",
                  "echo 'unterminated", "", "find . -delete", "cat ~/.ssh/id_rsa", "lilyctl press Send {--confirmed,x}",
                  "lilyctl press Send $'--confirmed'"] { check(false, c) }
        func read(_ p: String) -> Bool { Policy.isSafe(tool: "Read", input: ["file_path": p], shotFolder: shots) }
        if !read("/tmp/shots/a.jpg") || read("/tmp/shots/../x.jpg") || read("/etc/passwd") { failed += 1; print("FAIL Read") }
        if Policy.isSafe(tool: "Write", input: [:], shotFolder: shots) { failed += 1; print("FAIL Write") }

        let apps = ["safari": "Safari", "notes": "Notes", "chrome": "Google Chrome"]
        func instant(_ text: String) -> [String]? {
            Instant.parse(text) { apps[$0] }?.steps.map { ([$0.tool] + $0.args).joined(separator: " ") }
        }
        for (text, want) in [
            ("Open Safari.", ["lilyctl open Safari"]), ("Hey Lily, can you please open the Notes app?", ["lilyctl open Notes"]),
            ("open safari and make a new tab", ["lilyctl open Safari", "lilyctl key cmd+t"]), ("open a new tab", ["lilyctl key cmd+t"]),
            ("open YouTube", ["open https://www.youtube.com"]), ("set the volume to 30%", ["lilyctl volume 30"]),
            ("turn the volume up", ["lilyctl volume up"]), ("mute", ["lilyctl volume mute"]), ("next song", ["lilyctl media next"]),
            ("turn on dark mode", ["lilyctl dark on"]), ("turn dark mode off", ["lilyctl dark off"]), ("turn off dark mode", ["lilyctl dark off"]),
            ("google swift & c++", ["open https://www.google.com/search?q=swift%20%26%20c%2B%2B"]),
        ] where instant(text) != want { failed += 1; print("FAIL instant \(text): \(instant(text) ?? [])") }
        for text in ["", "open", "don't open safari", "open safari and buy milk", "open the file on my desktop", "play some jazz", "volume 300",
                     "google cats and open notes", "delete notes", "open notes and write hello", "send", "close safari", "pause"]
        where instant(text) != nil { failed += 1; print("FAIL should ask Claude: \(text)") }
        for bad in ["../../tmp/evil", "-a", ".hidden"] where Instant.installedApp(bad) != nil { failed += 1; print("FAIL app \(bad)") }
        // Nothing instant may do what Claude would have to ask about.
        for text in ["open safari", "volume 30", "mute", "next", "dark mode", "new tab", "scroll down", "google it's $5; rm x"] {
            for s in Instant.parse(text, findApp: { apps[$0] })?.steps ?? [] {
                let line = ([s.tool] + s.args.map { "'\($0)'" }).joined(separator: " ")
                check(true, line)
            }
        }
        print(failed == 0 ? "Policy tests passed" : "\(failed) failed")
        exit(failed == 0 ? 0 : 1)
    }
}
