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
        print(failed == 0 ? "Policy tests passed" : "\(failed) failed")
        exit(failed == 0 ? 0 : 1)
    }
}
