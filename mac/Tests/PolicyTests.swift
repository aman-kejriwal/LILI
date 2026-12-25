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
        func keeps(_ c: String) -> Bool { Policy.cannotDelete(tool: "Bash", input: ["command": c], shotFolder: shots) }
        for c in ["lilyctl press 'Send' --confirmed", "pmset -g batt | head -2", "curl -s https://example.com | grep hi", "cat ~/a.txt 2>/dev/null",
                  "osascript -e 'tell application \"Notes\" to quit'", "mkdir ~/new"] where !keeps(c) { failed += 1; print("FAIL should run: \(c)") }
        for c in ["cd ~/n && ls -la 'My Notes' && for f in 'My Notes'/*; do echo \"== $f\"; cat \"$f\"; echo; done", "cat ~/n/*.txt",
                  "for f in a b\ndo\ncat ${f}\ndone"] where !keeps(c) { failed += 1; print("FAIL should just read: \(c)") }
        for c in ["for f in *; do rm \"$f\"; done", "for f in *; do $f; done", "for PATH in /tmp; do ls; done", "for path in /tmp; do ls; done", "rm *",
                  "for f in *; do cat $f > $f; done", "for f in *; do lilyctl press \"$f\"; done", "for f in *; do open $f; done", "cat $(rm a)",
                  "for f in *; do cat \"$f\" | sh; done", "for f in a; do cat $g; done", "* a", "mdls -plist a b", "for f in *; do"]
        where keeps(c) && c != "for f in *; do" { failed += 1; print("FAIL loop must ask: \(c)") }
        for c in ["lilyctl type 'x' && rm a", "lilyctl open Notes; rm a; ls", "mkdir b && rm -rf a", "lilyctl key cmd+n && lilyctl press Delete --confirm-delete",
                  "lilyctl type \"$x\" && rm a"] where !Policy.mixesDelete(c) { failed += 1; print("FAIL must split: \(c)") }
        for c in ["rm a", "rm a && ls b", "cd b && rm a", "rm a; rm b", "lilyctl press Delete --confirm-delete", "lilyctl type 'rm a' && lilyctl ui",
                  "for f in *.tmp; do rm \"$f\"; done", "lilyctl open Notes && lilyctl ui"] where Policy.mixesDelete(c) { failed += 1; print("FAIL fine as one: \(c)") }
        for c in ["rm a", "rm -rf ~/x", "/bin/rm a", "sudo rm a", "ls; rm a", "ls\nrm a", "rmdir x", "unlink x", "find . -delete", "mv a b", "cp a b", "trash a",
                  "bash x.sh", "python3 -c 'x'", "osascript -e 'tell application \"Finder\" to delete file \"a\"'", "osascript -e 'do shell script \"rm a\"'",
                  "echo > a", "cat a > b", "echo $(rm a)", "eval 'rm a'", "xargs rm", "env rm a", "git clean -fd", "curl -o a https://x.com", "ls 2>/dev/nullx",
                  "lilyctl press 'Delete' --confirm-delete", "lilyctl key cmd+delete '--confirm-delete'", "open ~/evil.command", "echo a | tee b"]
        where keeps(c) { failed += 1; print("FAIL might delete, must ask: \(c)") }
        if Policy.isSafe(tool: "Bash", input: ["command": "lilyctl press Delete --confirm-delete"], shotFolder: shots)
            || Policy.cannotDelete(tool: "Write", input: [:], shotFolder: shots) { failed += 1; print("FAIL confirm-delete") }
        let t = NSTemporaryDirectory() + "lily-preview-test"
        try? FileManager.default.createDirectory(atPath: t, withIntermediateDirectories: true)
        for (n, text) in [("a", "same"), ("b", "same"), ("c", "taxi")] { try? text.write(toFile: "\(t)/\(n)", atomically: true, encoding: .utf8) }
        for (c, want) in [("rm '/x/a b' /x/c", ["/x/a b", "/x/c"]), ("cd /x && rm -f a", ["/x/a"]), ("rm a", nil), ("rm /x/*", nil), ("ls", nil)] as [(String, [String]?)]
        where DeletePreview.targets(c) != want { failed += 1; print("FAIL targets: \(c)") }
        if !DeletePreview.describe(["\(t)/a"]).contains("stays in: b") || !DeletePreview.describe(["\(t)/c"]).contains("No identical")
            || !DeletePreview.describe(["\(t)/a", "\(t)/b"]).contains("No identical") || !DeletePreview.describe(["\(t)/c"]).contains("taxi") { failed += 1; print("FAIL preview") }
        for n in ["a", "b", "c"] { try? FileManager.default.removeItem(atPath: "\(t)/\(n)") }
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
