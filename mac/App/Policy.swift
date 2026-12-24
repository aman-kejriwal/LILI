import Foundation

/// Decides which Claude Code tool calls run immediately and which need the user's click.
/// It is an allowlist: anything it does not fully understand is asked about.
enum Policy {
    static func isSafe(tool: String, input: [String: Any], shotFolder: String) -> Bool {
        switch tool {
        case "WebSearch":
            return true
        case "Read":
            guard let path = input["file_path"] as? String else { return false }
            let real = URL(fileURLWithPath: path).resolvingSymlinksInPath().path
            let root = URL(fileURLWithPath: shotFolder).resolvingSymlinksInPath().path
            return real.hasPrefix(root + "/") && real.hasSuffix(".jpg")
        case "Bash":
            if input["dangerouslyDisableSandbox"] as? Bool == true { return false }
            guard let command = input["command"] as? String, let parts = split(command), !parts.isEmpty else { return false }
            return parts.allSatisfy(isSafe(words:))
        default:
            return false
        }
    }

    private static let harmless: Set<String> = [
        "ls", "mdfind", "date", "cal", "pwd", "echo", "whoami", "sw_vers", "uptime", "df", "du", "sleep",
    ]

    private static func isSafe(words: [String]) -> Bool {
        guard let name = words.first else { return false }
        let args = Array(words.dropFirst())
        if name == "lilyctl" { return !args.contains("--confirmed") }
        if name == "date" { return args.allSatisfy { $0.hasPrefix("+") } }
        if name == "pmset" { return args.first == "-g" }
        if name == "open" { return isSafeOpen(args) }
        return harmless.contains(name)
    }

    /// Apps and web links only. Opening a file can run it (.command, .app, .pkg).
    private static func isSafeOpen(_ args: [String]) -> Bool {
        var rest = args
        if rest.first == "-a" {
            guard rest.count >= 2, !rest[1].contains("/") else { return false }
            rest.removeFirst(2)
            if rest.isEmpty { return true }
        }
        return !rest.isEmpty && rest.allSatisfy {
            let url = $0.lowercased()
            return url.hasPrefix("https://") || url.hasPrefix("http://")
        }
    }

    /// Splits a command into simple commands. Returns nil for anything beyond plain words,
    /// quotes and the separators && || ; | newline (so: expansion, redirection, subshells).
    static func split(_ command: String) -> [[String]]? {
        var commands: [[String]] = [], words: [String] = [], word = "", inWord = false
        let c = Array(command.unicodeScalars)
        var i = 0
        func endWord() { if inWord { words.append(word); word = ""; inWord = false } }
        func endCommand() { endWord(); if !words.isEmpty { commands.append(words); words = [] } }

        while i < c.count {
            let ch = c[i]
            switch ch {
            case "'":
                inWord = true
                i += 1
                while i < c.count, c[i] != "'" { word.unicodeScalars.append(c[i]); i += 1 }
                if i >= c.count { return nil }
            case "\"":
                inWord = true
                i += 1
                while i < c.count, c[i] != "\"" {
                    if c[i] == "$" || c[i] == "`" { return nil }
                    if c[i] == "\\" {
                        guard i + 1 < c.count, c[i + 1] == "\"" || c[i + 1] == "\\" else { return nil }
                        i += 1
                    }
                    word.unicodeScalars.append(c[i]); i += 1
                }
                if i >= c.count { return nil }
            case " ", "\t":
                endWord()
            case "\n", ";":
                endCommand()
            case "&":
                guard i + 1 < c.count, c[i + 1] == "&" else { return nil }
                i += 1
                endCommand()
            case "|":
                if i + 1 < c.count, c[i + 1] == "|" { i += 1 }
                endCommand()
            case "\\":
                guard i + 1 < c.count, c[i + 1] == "'" || c[i + 1] == "\"" || c[i + 1] == " " else { return nil }
                i += 1
                inWord = true
                word.unicodeScalars.append(c[i])
            case "$", "`", "<", ">", "(", ")", "{", "}", "[", "]", "*", "?", "#", "\r", "\0":
                return nil
            default:
                inWord = true
                word.unicodeScalars.append(ch)
            }
            i += 1
        }
        endCommand()
        return commands
    }
}
