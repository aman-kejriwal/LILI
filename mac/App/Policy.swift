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

    /// Whether a call is known not to delete or overwrite files. Even "Allow everything" only covers these;
    /// scripts, unknown commands and anything unclear still need the owner's click.
    static func cannotDelete(tool: String, input: [String: Any], shotFolder: String) -> Bool {
        if isSafe(tool: tool, input: input, shotFolder: shotFolder) || tool == "Read" { return true }
        guard tool == "Bash", input["dangerouslyDisableSandbox"] as? Bool != true, let command = input["command"] as? String else { return false }
        // Throwing error messages away is common and harmless.
        let plain = command.replacingOccurrences(of: #"(?<= )2>(/dev/null|&1)(?=$|[ ;|\n])"#, with: "", options: .regularExpression)
        if onlyReads(plain) { return true }
        guard let parts = split(plain), !parts.isEmpty else { return false }
        return parts.allSatisfy { isSafe(words: $0) || cannotDelete(words: $0) }
    }

    // None of these can write a file, whatever arguments they get.
    private static let readers: Set<String> = ["cat", "head", "tail", "grep", "wc", "ls", "echo", "stat", "cd", "cmp"]

    /// Allows `for f in folder/*; do cat "$f"; done`. A `*` or `$f` could stand for anything, so only readers may use them.
    private static func onlyReads(_ command: String) -> Bool {
        var text = command
        // Named here because assigning some variables, such as PATH, changes which program runs.
        for name in ["f", "file", "i", "x", "n", "note", "item", "name"] where text.range(of: "\\bfor \(name) in ", options: .regularExpression) != nil {
            text = text.replacingOccurrences(of: "\\$(\\{\(name)\\}|\(name)(?![A-Za-z0-9_]))", with: "ANY", options: .regularExpression)
        }
        text = text.replacingOccurrences(of: "*", with: "ANY")
        guard let parts = split(text), !parts.isEmpty else { return false }
        return parts.allSatisfy { part in
            if part[0] == "for" { return part.count > 3 && part[1].allSatisfy(\.isLowercase) && part[2] == "in"
                && ["f", "file", "i", "x", "n", "note", "item", "name"].contains(part[1]) }
            if part == ["done"] || part == ["do"] { return true }
            return readers.contains(part[0] == "do" ? part[1] : part[0])
        }
    }

    /// Whether a command deletes something and also does other work. One card would then cover both,
    /// so declining the delete would lose the work, and allowing the work would allow the delete.
    static func mixesDelete(_ command: String) -> Bool {
        let removers: Set<String> = ["rm", "/bin/rm", "rmdir", "unlink", "trash", "srm", "shred"]
        guard let parts = split(command) else {
            return command.range(of: #"\b(rm|rmdir|unlink|trash|srm|shred)\s|--confirm-delete"#, options: .regularExpression) != nil
                && command.range(of: #"\b(lilyctl (?!ui|read|wait)[a-z]+ .*(&&|;|\n|\|)|(open|osascript|mkdir|mv|cp|touch|curl) )"#, options: .regularExpression) != nil
        }
        func deletes(_ p: [String]) -> Bool {
            removers.contains(p[0]) || p[0] == "sudo" && p.count > 1 && removers.contains(p[1]) || p[0] == "lilyctl" && p.contains("--confirm-delete")
                || p[0] == "find" && p.contains("-delete")
        }
        func onlyLooks(_ p: [String]) -> Bool {
            readers.contains(p[0]) || ["true", "sleep"].contains(p[0]) || p[0] == "lilyctl" && p.count > 1 && ["ui", "read", "wait"].contains(p[1])
        }
        return parts.contains(where: deletes) && !parts.allSatisfy { deletes($0) || onlyLooks($0) }
    }

    private static let keepsFiles: Set<String> = ["cat", "head", "tail", "grep", "wc", "cut", "tr", "stat", "which", "ps", "cd", "mkdir", "touch"]
    private static let documents: Set<String> = ["pdf", "txt", "md", "csv", "png", "jpg", "jpeg", "heic", "gif", "mp3", "m4a", "mp4", "mov",
                                                 "doc", "docx", "xls", "xlsx", "ppt", "pptx", "pages", "numbers", "key"]

    private static func cannotDelete(words: [String]) -> Bool {
        let args = Array(words.dropFirst())
        switch words[0] {
        case "lilyctl": return !args.contains("--confirm-delete")
        case "curl": return args.allSatisfy { ["-s", "-S", "-L", "-sS", "-sL", "-sSL"].contains($0) || $0.hasPrefix("https://") }
        case "osascript":
            return args.count == 2 && args[0] == "-e" && args[1].range(
                of: #"^(tell application "[^"]+" to (quit|activate|play|pause|playpause|next track|previous track)|quit app "[^"]+"|(get|set) volume [a-z0-9 ]+)$"#,
                options: .regularExpression) != nil
        case "open":
            // Documents and folders. Other files can be programs.
            return !args.isEmpty && args.allSatisfy {
                let path = ($0 as NSString).expandingTildeInPath
                var folder: ObjCBool = false
                let exists = FileManager.default.fileExists(atPath: path, isDirectory: &folder)
                let kind = (path as NSString).pathExtension.lowercased()
                return !$0.hasPrefix("-") && exists && (documents.contains(kind) || folder.boolValue && kind.isEmpty)
            }
        default: return keepsFiles.contains(words[0])
        }
    }

    private static let harmless: Set<String> = [
        "ls", "mdfind", "date", "cal", "pwd", "echo", "whoami", "sw_vers", "uptime", "df", "du", "sleep",
    ]

    private static func isSafe(words: [String]) -> Bool {
        guard let name = words.first else { return false }
        let args = Array(words.dropFirst())
        if name == "lilyctl" { return !args.contains("--confirmed") && !args.contains("--confirm-delete") }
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
