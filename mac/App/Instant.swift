import Foundation

/// Runs simple commands ("open Notes", "volume 30") on this Mac without asking Claude.
/// It only accepts a request it understands completely; everything else returns nil and goes to Claude.
struct Instant: Equatable {
    struct Step: Equatable { let tool: String, args: [String], done: String }
    let steps: [Step]
    var reply: String { steps.map(\.done).joined(separator: ", then ") + "." }

    /// `findApp` turns a spoken name into the name of an installed app.
    static func parse(_ text: String, findApp: (String) -> String? = installedApp) -> Instant? {
        let t = tidy(text)
        if let whole = step(t, findApp) { return Instant(steps: [whole]) }
        let marked = t.replacingOccurrences(of: #",? and then |,? then |,? and |, "#, with: "\n", options: .regularExpression)
        let parts = marked.components(separatedBy: "\n")
        guard (2...4).contains(parts.count) else { return nil }
        let steps = parts.compactMap { step($0, findApp) }
        // After a search, "and …" may be more search words, so Claude decides.
        guard steps.count == parts.count, !steps.dropLast().contains(where: { $0.done.hasPrefix("Searched") }) else { return nil }
        return Instant(steps: steps)
    }

    private static func tidy(_ text: String) -> String {
        var t = text.lowercased().components(separatedBy: .whitespacesAndNewlines).filter { !$0.isEmpty }.joined(separator: " ")
        t = t.replacingOccurrences(of: #"[.!?]+$"#, with: "", options: .regularExpression)
        t = t.replacingOccurrences(of: #"^((hey|hi|ok|okay) )?lily,? "#, with: "", options: .regularExpression)
        t = t.replacingOccurrences(of: #"^((can|could|would) you )?(please )?"#, with: "", options: .regularExpression)
        return t.replacingOccurrences(of: #",? please$"#, with: "", options: .regularExpression)
    }

    /// The groups of a pattern that matches all of `t`.
    private static func match(_ t: String, _ pattern: String) -> [String]? {
        guard let r = try? NSRegularExpression(pattern: "^(?:\(pattern))$"),
              let m = r.firstMatch(in: t, range: NSRange(t.startIndex..., in: t)) else { return nil }
        return (1..<m.numberOfRanges).map { Range(m.range(at: $0), in: t).map { String(t[$0]) } ?? "" }
    }

    private static func step(_ t: String, _ findApp: (String) -> String?) -> Step? {
        func ctl(_ args: String..., done: String) -> Step { Step(tool: "lilyctl", args: args, done: done) }

        if match(t, #"(?:open |make )?(?:a )?new tab"#) != nil { return ctl("key", "cmd+t", done: "Pressed Command-T for a new tab") }
        if let g = match(t, #"(?:open|launch|start|switch to|go to)(?: up)? (?:the )?(.+?)(?: app)?"#) {
            if let app = findApp(g[0]) { return ctl("open", app, done: "Opened \(app)") }
            if let site = sites[g[0]] { return Step(tool: "open", args: [site], done: "Opened \(g[0])") }
            return nil
        }
        if let g = match(t, #"(?:(?:set|turn|change|put) )?(?:the )?volume(?: up| down)?(?: to| at)? (\d{1,3})(?: ?%| percent)?"#),
           let n = Int(g[0]), n <= 100 {
            return ctl("volume", "\(n)", done: "Volume is at \(n)")
        }
        if match(t, #"(?:turn )?(?:the )?(?:volume|sound) up|turn up (?:the )?(?:volume|sound)|louder"#) != nil {
            return ctl("volume", "up", done: "Turned it up")
        }
        if match(t, #"(?:turn )?(?:the )?(?:volume|sound) down|turn down (?:the )?(?:volume|sound)|quieter"#) != nil {
            return ctl("volume", "down", done: "Turned it down")
        }
        if match(t, #"mute(?: (?:the )?(?:volume|sound|mac))?"#) != nil { return ctl("volume", "mute", done: "Muted") }
        if match(t, #"unmute(?: (?:the )?(?:volume|sound|mac))?"#) != nil { return ctl("volume", "unmute", done: "Unmuted") }
        if match(t, #"(?:next|skip)(?: (?:the |this )?(?:song|track))?"#) != nil { return ctl("media", "next", done: "Skipped") }
        if match(t, #"(?:play )?(?:the )?previous (?:song|track)"#) != nil { return ctl("media", "previous", done: "Went back a track") }
        if let g = match(t, #"(?:turn |switch )?(?:on )?dark mode(?: (on|off))?"#) {
            let off = g[0] == "off"
            return ctl("dark", off ? "off" : "on", done: "Dark mode is \(off ? "off" : "on")")
        }
        if match(t, #"turn off dark mode|(?:turn |switch )?(?:on |to )?light mode"#) != nil { return ctl("dark", "off", done: "Dark mode is off") }
        if let g = match(t, #"scroll (up|down)"#) { return ctl("scroll", g[0], done: "Scrolled \(g[0])") }
        if let g = match(t, #"(?:google|search google for|search the web for) (.+)"#) {
            return search("https://www.google.com/search?q=", g[0], on: "Google")
        }
        if let g = match(t, #"search youtube for (.+)"#) {
            return search("https://www.youtube.com/results?search_query=", g[0], on: "YouTube")
        }
        return nil
    }

    private static func search(_ base: String, _ words: String, on site: String) -> Step? {
        // "Google cats and find me a hotel" may be two requests, so Claude decides.
        guard match(words, #".*(?:,|\b(?:and|then)\b).*"#) == nil,
              let q = words.addingPercentEncoding(withAllowedCharacters: .alphanumerics) else { return nil }
        return Step(tool: "open", args: [base + q], done: "Searched \(site) for \(words)")
    }

    private static let sites = [
        "youtube": "https://www.youtube.com", "gmail": "https://mail.google.com", "google": "https://www.google.com",
        "github": "https://github.com", "google maps": "https://www.google.com/maps", "google drive": "https://drive.google.com",
        "google docs": "https://docs.google.com", "netflix": "https://www.netflix.com", "reddit": "https://www.reddit.com",
    ]
    private static let nicknames = [
        "chrome": "Google Chrome", "vs code": "Visual Studio Code", "vscode": "Visual Studio Code", "settings": "System Settings",
        "system preferences": "System Settings", "face time": "FaceTime", "whats app": "WhatsApp", "voice memos": "VoiceMemos",
        "find my": "FindMy", "text edit": "TextEdit", "quicktime": "QuickTime Player",
    ]

    /// Looks the app up on disk, so a newly installed one works straight away.
    static func installedApp(_ spoken: String) -> String? {
        let name = nicknames[spoken] ?? spoken
        if name == "finder" { return "Finder" }
        guard !name.contains("/"), !name.hasPrefix("."), !name.hasPrefix("-") else { return nil }
        for folder in ["/Applications", "/System/Applications", "/System/Applications/Utilities", "/Applications/Utilities",
                       NSHomeDirectory() + "/Applications"] {
            let url = URL(fileURLWithPath: "\(folder)/\(name).app")
            // The disk ignores case; ask it for the real spelling.
            if let real = try? url.resourceValues(forKeys: [.nameKey]).name { return String(real.dropLast(4)) }
        }
        return nil
    }
}
