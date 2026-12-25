// lilyctl: the hands and eyes Claude Code uses, run from Bash. Permissions come from Lily.app, which starts it.
import AppKit
import ApplicationServices
import Carbon.HIToolbox

func fail(_ message: String) -> Never { FileHandle.standardError.write(Data((message + "\n").utf8)); exit(1) }

var args = Array(CommandLine.arguments.dropFirst())
func flag(_ name: String) -> Bool {
    guard let i = args.firstIndex(of: name) else { return false }
    args.remove(at: i); return true
}
let verb = args.isEmpty ? "help" : args.removeFirst()
// For typed text, flags are only recognised after the text, so they can't be typed by accident or lost.
func confirmation(_ name: String) -> Bool { verb == "type" ? (args.count > 1 && args.last == name && args.popLast() != nil) : flag(name) }
let confirmedDelete = confirmation("--confirm-delete")
let confirmed = confirmation("--confirmed") || confirmedDelete

func number(_ i: Int) -> Double {
    guard i < args.count, let n = Double(args[i]), n.isFinite else { fail("lilyctl \(verb): expected a number at position \(i + 1)") }
    return n
}

// MARK: Guards

func needControl() {
    if !AXIsProcessTrusted() { fail("Accessibility is off for Lily. The owner must allow it in System Settings > Privacy & Security > Accessibility.") }
}

func frontApp() -> NSRunningApplication {
    let list = CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID) as? [[String: Any]] ?? []
    if let app = NSWorkspace.shared.frontmostApplication { return app }
    for w in list where w[kCGWindowLayer as String] as? Int == 0 {
        if let pid = w[kCGWindowOwnerPID as String] as? pid_t, let app = NSRunningApplication(processIdentifier: pid) { return app }
    }
    fail("No app is in front.")
}

// The app Claude believes it is working in. Lily sets it when a task starts; `open` and `ui` update it.
let targetFile = ProcessInfo.processInfo.environment["LILY_TARGET"]

func setTarget(_ app: NSRunningApplication) {
    if let targetFile { try? "\(app.processIdentifier)".write(toFile: targetFile, atomically: true, encoding: .utf8) }
}

/// Refuses input when another app has come to the front, so keys never land in the wrong place.
func needTarget() {
    needControl()
    guard let targetFile, let pid = try? String(contentsOfFile: targetFile, encoding: .utf8) else { return }
    let front = frontApp()
    if pid != "\(front.processIdentifier)" {
        fail("Stopped: \(front.localizedName ?? "another app") is now in front. Run lilyctl ui to continue there, or lilyctl open to go back.")
    }
}

func requireConfirmation(_ what: String) {
    if !confirmed { fail("needs confirmation: \(what). Rerun only this step with --confirmed.") }
}

/// Deleting has its own flag, which Lily never approves without the owner's click.
func requireDeleteConfirmation(_ what: String) {
    if !confirmedDelete { fail("needs confirmation: \(what). Rerun only this step with --confirm-delete.") }
}

func guardLabel(_ label: String, _ doing: String) {
    if deletes(label) { requireDeleteConfirmation("\(doing) \"\(label)\"") }
    if isRisky(label) { requireConfirmation("\(doing) \"\(label)\"") }
}

/// Delete keys outside a text box act on files, and Return can accept a "Move to Trash?" question.
func guardDeletion(key code: Int) {
    let app = AXUIElementCreateApplication(frontApp().processIdentifier)
    AXUIElementSetMessagingTimeout(app, 1)
    let focus = attribute(app, kAXFocusedUIElementAttribute).map { $0 as! AXUIElement }
    let node = focus.flatMap(read)
    if code == kVK_Delete || code == kVK_ForwardDelete {
        if !["AXTextField", "AXTextArea", "AXComboBox", "AXSearchField"].contains(node?.role ?? "") { requireDeleteConfirmation("this key can delete the selected item") }
    } else if [kVK_Return, kVK_Space].contains(code) {
        if let node, node.role != "AXTextArea", node.role != "AXTextField" { guardLabel(node.label, "choosing") }
        guard let w = attribute(app, kAXFocusedWindowAttribute) else { return }
        let window = w as! AXUIElement
        let sheets = (read(window)?.children ?? []).filter { attribute($0, kAXRoleAttribute) as? String == kAXSheetRole }
        for e in [window] + sheets {
            if let b = attribute(e, kAXDefaultButtonAttribute), let button = read(b as! AXUIElement) { guardLabel(button.label, "Return would press") }
        }
    }
}

let shells: Set<String> = ["com.apple.Terminal", "com.googlecode.iterm2", "com.mitchellh.ghostty", "dev.warp.Warp-Stable",
                           "net.kovidgoyal.kitty", "org.alacritty", "com.github.wez.wezterm", "com.apple.ScriptEditor2"]
let chats: Set<String> = ["com.apple.MobileSMS", "net.whatsapp.WhatsApp", "com.tinyspeck.slackmacgap", "ru.keepcoder.Telegram",
                          "com.hnc.Discord", "com.microsoft.teams2", "org.whispersystems.signal-desktop", "com.facebook.archon"]

func guardKeys(submits: Bool) {
    let id = frontApp().bundleIdentifier ?? ""
    if shells.contains(id) { requireDeleteConfirmation("typing into \(frontApp().localizedName ?? "a terminal") can run commands; prefer Bash") }
    if submits, chats.contains(id) { requireConfirmation("Return sends a message in \(frontApp().localizedName ?? "this app")") }
    if IsSecureEventInputEnabled() { fail("A password field is focused. Ask the owner to type it.") }
}

func deletes(_ label: String) -> Bool {
    label.range(of: #"\b(delete|erase|trash|bin|remove|empty|uninstall|discard|don.t save|replace|overwrite)\b"#,
                options: [.regularExpression, .caseInsensitive]) != nil
}

func isRisky(_ label: String) -> Bool {
    label.range(of: #"\b(send|delete|buy|pay|purchase|order|checkout|check out|post|publish|tweet|erase|trash|remove|transfer|submit|confirm|unsubscribe|empty|uninstall|sign out|log out|shut down|restart|discard|don.t save)\b"#,
                options: [.regularExpression, .caseInsensitive]) != nil
}

/// Tells Lily's floating window to let clicks through, or to vanish for a screenshot.
func yieldPanel(_ kind: String) {
    DistributedNotificationCenter.default().postNotificationName(
        Notification.Name("com.lily.mac.yield"), object: kind, userInfo: nil, deliverImmediately: true)
    usleep(kind == "shot" ? 180_000 : 60_000)
}

// MARK: Accessibility tree

struct Node {
    let element: AXUIElement, role: String, label: String, value: String, frame: CGRect, enabled: Bool, children: [AXUIElement]
    var center: CGPoint { CGPoint(x: frame.midX, y: frame.midY) }
    var kind: String { role.hasPrefix("AX") ? String(role.dropFirst(2)) : role }
}

let names = [kAXRoleAttribute, kAXTitleAttribute, kAXDescriptionAttribute, kAXValueAttribute, kAXPositionAttribute,
             kAXSizeAttribute, kAXEnabledAttribute, kAXChildrenAttribute, kAXPlaceholderValueAttribute, kAXHelpAttribute, kAXSubroleAttribute]

func read(_ e: AXUIElement) -> Node? {
    var raw: CFArray?
    guard AXUIElementCopyMultipleAttributeValues(e, names as CFArray, AXCopyMultipleAttributeOptions(), &raw) == .success,
          let v = raw as? [AnyObject], v.count == names.count else { return nil }
    func text(_ i: Int) -> String { (v[i] as? String ?? "").replacingOccurrences(of: "\n", with: " ").trimmingCharacters(in: .whitespaces) }
    var p = CGPoint.zero, s = CGSize.zero
    if CFGetTypeID(v[4]) == AXValueGetTypeID() { AXValueGetValue(v[4] as! AXValue, .cgPoint, &p) }
    if CFGetTypeID(v[5]) == AXValueGetTypeID() { AXValueGetValue(v[5] as! AXValue, .cgSize, &s) }
    let secure = text(10) == kAXSecureTextFieldSubrole
    let written = text(0) == "AXTextArea" ? (v[3] as? String ?? "") : text(3) // Line breaks matter in documents.
    let value = secure ? "(password)" : (v[3] as? NSNumber).map { "\($0)" } ?? written
    let label = [1, 2, 8, 9].map(text).first { !$0.isEmpty } ?? ""
    return Node(element: e, role: text(0), label: label, value: value, frame: CGRect(origin: p, size: s),
                enabled: (v[6] as? Bool) ?? true, children: v[7] as? [AXUIElement] ?? [])
}

func attribute(_ e: AXUIElement, _ name: String) -> AnyObject? {
    var v: AnyObject?
    return AXUIElementCopyAttributeValue(e, name as CFString, &v) == .success ? v : nil
}

func frontWindow() -> (app: NSRunningApplication, root: AXUIElement) {
    let app = frontApp()
    let e = AXUIElementCreateApplication(app.processIdentifier)
    AXUIElementSetMessagingTimeout(e, 1)
    // Chrome and Electron only build their trees when asked.
    let id = app.bundleIdentifier ?? ""
    if !id.hasPrefix("com.apple.") {
        let woke = AXUIElementSetAttributeValue(e, "AXManualAccessibility" as CFString, kCFBooleanTrue) == .success
        if !woke, id.contains("Chrome") || id.contains("chromium") || id.contains("Brave") || id.contains("edgemac") {
            AXUIElementSetAttributeValue(e, "AXEnhancedUserInterface" as CFString, kCFBooleanTrue)
        }
    }
    let w = attribute(e, kAXFocusedWindowAttribute) ?? attribute(e, kAXMainWindowAttribute)
    return (app, w.map { $0 as! AXUIElement } ?? e)
}

/// Visits on-screen nodes, nearest the root first, within a time budget.
func walk(_ root: AXUIElement, seconds: Double = 2.5, into: (Node) -> Bool = { _ in true }, _ visit: (Node) -> Bool) {
    let deadline = Date().addingTimeInterval(seconds)
    guard let top = read(root) else { return }
    let bounds = top.frame.isEmpty ? CGRect.infinite : top.frame
    var queue = [top], i = 0
    while i < queue.count, Date() < deadline {
        let n = queue[i]; i += 1
        if !visit(n) { return }
        if !into(n) { continue }
        for c in n.children.prefix(300) {
            guard let child = read(c), child.role != "AXMenuBar" else { continue }
            if child.frame.isEmpty || child.frame.intersects(bounds) { queue.append(child) }
        }
    }
}

let controls: Set<String> = ["AXButton", "AXTextField", "AXTextArea", "AXCheckBox", "AXRadioButton", "AXPopUpButton", "AXMenuButton", "AXLink",
                             "AXMenuItem", "AXSlider", "AXComboBox", "AXTab", "AXCell", "AXRow", "AXDisclosureTriangle", "AXSwitch", "AXSearchField"]

func collect() -> (app: NSRunningApplication, title: String, nodes: [Node]) {
    let (app, root) = frontWindow()
    var nodes: [Node] = [], seen = Set<String>()
    walk(root) { n in
        let content = n.label + n.value
        guard !n.frame.isEmpty, controls.contains(n.role) ? !(content.isEmpty && ["AXCell", "AXRow"].contains(n.role))
                : ["AXStaticText", "AXHeading", "AXImage"].contains(n.role) && !content.isEmpty else { return true }
        if seen.insert("\(n.role)\(content)\(Int(n.frame.midX)),\(Int(n.frame.midY))").inserted { nodes.append(n) }
        return nodes.count < 260
    }
    return (app, attribute(root, kAXTitleAttribute) as? String ?? "", nodes)
}

func labelOfElement(at p: CGPoint) -> String {
    var e: AXUIElement?
    guard AXUIElementCopyElementAtPosition(AXUIElementCreateSystemWide(), Float(p.x), Float(p.y), &e) == .success, let e, let n = read(e) else { return "" }
    // Large areas such as a document or message body aren't button labels.
    return n.label.isEmpty && n.value.count < 40 && n.role == "AXStaticText" ? n.value : n.label
}

// MARK: Input

func post(_ e: CGEvent?) { e?.post(tap: .cghidEventTap); usleep(8_000) }

func mouse(_ type: CGEventType, _ p: CGPoint, _ button: CGMouseButton = .left, clicks: Int64 = 1) {
    let e = CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: p, mouseButton: button)
    e?.setIntegerValueField(.mouseEventClickState, value: clicks)
    post(e)
}

let keyCodes: [String: Int] = {
    var m: [String: Int] = [
        "return": kVK_Return, "enter": kVK_Return, "tab": kVK_Tab, "esc": kVK_Escape, "escape": kVK_Escape, "space": kVK_Space,
        "delete": kVK_Delete, "backspace": kVK_Delete, "forwarddelete": kVK_ForwardDelete, "up": kVK_UpArrow, "down": kVK_DownArrow,
        "left": kVK_LeftArrow, "right": kVK_RightArrow, "home": kVK_Home, "end": kVK_End, "pageup": kVK_PageUp, "pagedown": kVK_PageDown,
        "f1": kVK_F1, "f2": kVK_F2, "f3": kVK_F3, "f4": kVK_F4, "f5": kVK_F5, "f6": kVK_F6, "f7": kVK_F7, "f8": kVK_F8,
        "f9": kVK_F9, "f10": kVK_F10, "f11": kVK_F11, "f12": kVK_F12,
        ",": kVK_ANSI_Comma, ".": kVK_ANSI_Period, "/": kVK_ANSI_Slash, ";": kVK_ANSI_Semicolon, "'": kVK_ANSI_Quote, "`": kVK_ANSI_Grave,
        "[": kVK_ANSI_LeftBracket, "]": kVK_ANSI_RightBracket, "-": kVK_ANSI_Minus, "=": kVK_ANSI_Equal, "plus": kVK_ANSI_Equal, "\\": kVK_ANSI_Backslash,
    ]
    let letters = [kVK_ANSI_A, kVK_ANSI_B, kVK_ANSI_C, kVK_ANSI_D, kVK_ANSI_E, kVK_ANSI_F, kVK_ANSI_G, kVK_ANSI_H, kVK_ANSI_I, kVK_ANSI_J,
                   kVK_ANSI_K, kVK_ANSI_L, kVK_ANSI_M, kVK_ANSI_N, kVK_ANSI_O, kVK_ANSI_P, kVK_ANSI_Q, kVK_ANSI_R, kVK_ANSI_S, kVK_ANSI_T,
                   kVK_ANSI_U, kVK_ANSI_V, kVK_ANSI_W, kVK_ANSI_X, kVK_ANSI_Y, kVK_ANSI_Z]
    for (c, k) in zip("abcdefghijklmnopqrstuvwxyz", letters) { m[String(c)] = k }
    let digits = [kVK_ANSI_0, kVK_ANSI_1, kVK_ANSI_2, kVK_ANSI_3, kVK_ANSI_4, kVK_ANSI_5, kVK_ANSI_6, kVK_ANSI_7, kVK_ANSI_8, kVK_ANSI_9]
    for (i, k) in digits.enumerated() { m["\(i)"] = k }
    return m
}()

func press(_ code: Int, _ flags: CGEventFlags = []) {
    for down in [true, false] {
        let e = CGEvent(keyboardEventSource: nil, virtualKey: CGKeyCode(code), keyDown: down)
        e?.flags = flags
        post(e)
    }
}

/// Opens or focuses an app and waits until it is in front.
func openApp(_ name: String) -> NSRunningApplication {
    if name.contains("/") { fail("lilyctl open takes an app name. Use open for links.") }
    let p = Process()
    p.executableURL = URL(fileURLWithPath: "/usr/bin/open"); p.arguments = ["-a", name]
    try? p.run(); p.waitUntilExit()
    if p.terminationStatus != 0 { fail("Could not open \(name).") }
    let want = name.lowercased().replacingOccurrences(of: ".app", with: "")
    let deadline = Date().addingTimeInterval(5)
    while Date() < deadline {
        RunLoop.current.run(until: Date().addingTimeInterval(0.02))
        if let app = NSWorkspace.shared.frontmostApplication, app.isFinishedLaunching,
           (app.localizedName ?? "").lowercased().contains(want) || app.bundleURL?.lastPathComponent.lowercased().hasPrefix(want) == true {
            setTarget(app)
            return app
        }
    }
    fail("Opened \(name), but \(NSWorkspace.shared.frontmostApplication?.localizedName ?? "another app") is still in front.")
}

/// `together` is how many characters go in one key event. Text boxes take several; other views, like Calculator, only read the first.
func send(_ text: String, together: Int = 16) {
    for (i, line) in text.components(separatedBy: "\n").enumerated() {
        if i > 0 { press(kVK_Return) }
        var chunk: [UniChar] = []
        func flush() {
            guard !chunk.isEmpty else { return }
            for down in [true, false] {
                let e = CGEvent(keyboardEventSource: nil, virtualKey: 0, keyDown: down)
                e?.flags = []
                e?.keyboardSetUnicodeString(stringLength: chunk.count, unicodeString: chunk)
                post(e)
            }
            chunk = []
        }
        for ch in line { // Whole characters, so emoji are never cut in half.
            if chunk.count + ch.utf16.count > together { flush() }
            chunk += Array(ch.utf16)
        }
        flush()
    }
}

/// What a text box holds and where its cursor is.
struct Field {
    let role: String, value: String, head: String, tail: String
    func with(_ typed: String) -> String { head + typed + tail }
    /// What is left to type if only the end of `typed` is missing; nil if anything else is different.
    func missing(of typed: String, in now: String) -> String? {
        guard now.count >= head.count + tail.count, now.hasPrefix(head), now.hasSuffix(tail) else { return nil }
        let landed = String(now.dropFirst(head.count).dropLast(tail.count))
        return landed != typed && typed.hasPrefix(landed) ? String(typed.dropFirst(landed.count)) : nil
    }
}

func focusedText() -> Field? {
    let app = AXUIElementCreateApplication(frontApp().processIdentifier)
    AXUIElementSetMessagingTimeout(app, 1)
    guard let f = attribute(app, kAXFocusedUIElementAttribute) else { return nil }
    let e = f as! AXUIElement
    guard let role = attribute(e, kAXRoleAttribute) as? String, ["AXTextArea", "AXTextField", "AXComboBox", "AXSearchField"].contains(role),
          let value = attribute(e, kAXValueAttribute) as? String,
          let r = attribute(e, kAXSelectedTextRangeAttribute), CFGetTypeID(r) == AXValueGetTypeID() else { return nil }
    var range = CFRange()
    AXValueGetValue(r as! AXValue, .cfRange, &range)
    let all = value as NSString
    guard range.location >= 0, range.length >= 0, range.location + range.length <= all.length else { return nil }
    return Field(role: role, value: value, head: all.substring(to: range.location), tail: all.substring(from: range.location + range.length))
}

// MARK: Reading pages

/// The page itself: browsers also build side panels and new-tab footers out of web areas.
func webArea(_ root: AXUIElement) -> AXUIElement? {
    var best: AXUIElement?, size: CGFloat = 0
    walk(root, seconds: 1.5, into: { $0.role != "AXWebArea" }) { n in
        if n.role == "AXWebArea" {
            let real = ["http", "https", "file"].contains(URL(string: address(n.element))?.scheme ?? "")
            let area = max(n.frame.width * n.frame.height, 1) * (real ? 1000 : 1)
            if area > size { best = n.element; size = area }
        }
        return true
    }
    return best
}

/// All the text of a web page in one request, on screen or not.
func pageText(_ web: AXUIElement) -> String {
    var range: AnyObject?, text: AnyObject?
    guard AXUIElementCopyParameterizedAttributeValue(web, "AXTextMarkerRangeForUIElement" as CFString, web, &range) == .success, let range,
          AXUIElementCopyParameterizedAttributeValue(web, "AXStringForTextMarkerRange" as CFString, range, &text) == .success else { return "" }
    return text as? String ?? ""
}

func address(_ web: AXUIElement) -> String { (attribute(web, "AXURL") as? URL)?.absoluteString ?? "" }

/// The start of the text plus the paragraphs that best match `words`, or just a longer start.
func excerpt(_ text: String, _ words: String) -> String {
    let lines = text.components(separatedBy: .newlines).map { $0.replacingOccurrences(of: "\u{FFFC}", with: "").trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    // Matching on the first letters lets "started" find "start".
    let stems = Set(words.lowercased().components(separatedBy: CharacterSet.alphanumerics.inverted).filter { $0.count > 2 }.map { String($0.prefix(5)) })
    let whole = lines.joined(separator: "\n")
    if stems.isEmpty || whole.count < 6000 { return String(whole.prefix(6000)) + (whole.count > 6000 ? "\n(more: add words to find)" : "") }
    let lower = lines.map { $0.lowercased() }
    var score = [Double](repeating: 0, count: lines.count)
    for s in stems {
        let hits = lower.indices.filter { lower[$0].contains(s) }
        for i in hits { score[i] += log(Double(lines.count + 1) / Double(hits.count)) } // Rare words say more.
    }
    var picked: [Int] = [], size = 0
    for i in lines.indices.filter({ score[$0] > 0 }).sorted(by: { (score[$0], $1) > (score[$1], $0) }) {
        if size > 5000 || picked.count == 25 { break }
        picked.append(i); size += min(lines[i].count, 1200)
    }
    if picked.isEmpty { return String(whole.prefix(6000)) + "\n(none of those words are on the page)" }
    return whole.prefix(600) + "\n--- best matches for \"\(words)\" ---\n" + picked.sorted().map { String(lines[$0].prefix(1200)) }.joined(separator: "\n")
}

/// Prints the front page once it has loaded. `from` is the address just opened, so an older tab isn't read by mistake.
func readPage(words: String, from link: URL? = nil, previous: String = "") {
    let deadline = Date().addingTimeInterval(link == nil ? 3 : 10)
    var last = "", url = "", ready = false, steady = 0
    while !ready, Date() < deadline {
        RunLoop.current.run(until: Date().addingTimeInterval(0.15)) // Also lets macOS tell us which app is in front.
        guard let web = webArea(frontWindow().root) else {
            if link == nil, Date() > deadline.addingTimeInterval(-2) { break }
            continue
        }
        url = address(web)
        // Redirects change the address, so any new page counts.
        if let link, url == previous ? url != link.absoluteString : !url.hasPrefix("http") { continue }
        let text = pageText(web)
        steady = text == last ? steady + 1 : 0
        // Images and ads can load long after the words are there.
        ready = !text.isEmpty && steady >= ((attribute(web, "AXLoaded") as? Bool ?? true) ? 1 : text.count > 500 ? 4 : .max)
        last = text
    }
    let (app, root) = frontWindow()
    setTarget(app)
    print("App: \(app.localizedName ?? "?")  Window: \(attribute(root, kAXTitleAttribute) as? String ?? "")\(url.isEmpty ? "" : "  Address: \(url)")")
    if link != nil, last.isEmpty { fail("The page did not load in time. Try lilyctl read in a moment.") }
    if last.isEmpty { // Not a web page: gather the text of the window.
        var parts: [String] = []
        walk(root) { n in
            if ["AXStaticText", "AXHeading", "AXTextArea"].contains(n.role) { parts.append(n.value.isEmpty ? n.label : n.value) }
            return true
        }
        last = parts.joined(separator: "\n")
    }
    print(last.isEmpty ? "(nothing readable; try lilyctl shot)" : excerpt(last, words))
}

func script(_ source: String) {
    var error: NSDictionary?
    NSAppleScript(source: source)?.executeAndReturnError(&error)
    if let error { fail("\(error[NSAppleScript.errorMessage] ?? error)") }
}

/// Screenshots are shrunk so Claude sees them unscaled; this maps their pixels back to screen points.
let screen = CGDisplayBounds(CGMainDisplayID())
let shotScale = max(1, max(screen.width, screen.height) / 1400)

func point(_ i: Int, image: Bool) -> CGPoint {
    let k = image ? shotScale : 1
    return CGPoint(x: number(i) * k, y: number(i + 1) * k)
}

// MARK: Commands

switch verb {
case "open":
    guard let name = args.first else { fail("lilyctl open 'App'") }
    print("\(openApp(name).localizedName ?? name) is in front")

case "sum":
    var total = Decimal(0), seen: [Decimal: [String]] = [:]
    guard !args.isEmpty else { fail("lilyctl sum 'receipt 1=450' 'receipt 2=99.5'") }
    for a in args {
        guard let i = a.lastIndex(of: "="), let n = Decimal(string: a[a.index(after: i)...].filter { $0 != "," && $0 != " " }, locale: Locale(identifier: "en_US")),
              a[a.index(after: i)...].range(of: #"^ *-?[0-9][0-9,]*(\.[0-9]+)? *$"#, options: .regularExpression) != nil
        else { fail("Not an amount: \(a). Use 'name=123.45'.") }
        total += n; seen[n, default: []].append(String(a[..<i]))
        print("\(a[..<i]): \(n)")
    }
    print("Total of \(args.count): \(total)")
    for (n, who) in seen where who.count > 1 { print("Check: \(who.joined(separator: " and ")) are both \(n). If they are the same bill, count it once.") }

case "calc":
    needControl()
    // Calculator ignores typed × and ÷, and thousands separators.
    let sum = [("×", "*"), ("÷", "/"), ("−", "-"), (",", ""), (" ", "")].reduce(args.joined()) { $0.replacingOccurrences(of: $1.0, with: $1.1) }
    guard sum.range(of: #"^[0-9.()+*/%-]+$"#, options: .regularExpression) != nil else { fail("lilyctl calc '(12.5+3)*4' takes numbers and + - * / % ( ) only.") }
    _ = openApp("Calculator")
    func display() -> (sum: String, result: String) {
        var r = (sum: "", result: "")
        walk(frontWindow().root) { n in
            if n.role == "AXStaticText", n.label == "Last Expression" { r.sum = n.value }
            if n.role == "AXStaticText", n.label == "Edit field" { r.result = n.value }
            return true
        }
        return r
    }
    /// Calculator describes some numbers in words, such as "negative zero point one".
    func digits(_ t: String) -> String {
        let speller = NumberFormatter()
        speller.numberStyle = .spellOut; speller.locale = Locale(identifier: "en_US")
        var out = "", words: [String] = []
        func flush() {
            guard !words.isEmpty else { return }
            // The formatter only understands "sixty-four" with its hyphen.
            let phrase = words.joined(separator: " ").replacingOccurrences(
                of: #"\b(twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety) (?=(one|two|three|four|five|six|seven|eight|nine)\b)"#,
                with: "$1-", options: .regularExpression)
            out += speller.number(from: phrase).map { String(format: "%.12g", $0.doubleValue) } ?? phrase
            words = []
        }
        for w in t.lowercased().replacingOccurrences(of: ",", with: "").split(separator: " ").map(String.init) {
            if w == "negative" || w == "minus" { flush(); out += "-" }
            else if w.first?.isLetter == true { words.append(w) }
            else { flush(); out += w }
        }
        flush()
        return out
    }
    /// One spelling for a sum, so "0.10 × 2" and "zero point one * 2" compare equal.
    func symbols(_ t: String) -> String {
        let plain = digits(t).replacingOccurrences(of: "×", with: "*").replacingOccurrences(of: "÷", with: "/")
            .replacingOccurrences(of: "−", with: "-").filter { "0123456789.()+*/%-".contains($0) }
        var out = "", number = ""
        func flush() { if !number.isEmpty { out += Double(number).map { "\($0)" } ?? number; number = "" } }
        for c in plain { if c.isNumber || c == "." { number.append(c) } else { flush(); out.append(c) } }
        flush()
        return out
    }
    func waitFor(_ done: () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(1.5)
        repeat { if done() { return true }; usleep(50_000) } while Date() < deadline
        return false
    }
    for _ in 1...2 {
        needTarget()
        press(kVK_Escape); press(kVK_Escape) // Clears the old sum.
        guard waitFor({ ["", "0.0"].contains(symbols(display().result)) }) else { continue }
        send(sum, together: 1)
        // Only press Return once the whole sum is on the display.
        guard waitFor({ symbols(display().result) == symbols(sum) }) else { continue }
        needTarget()
        press(kVK_Return)
        if waitFor({ symbols(display().sum) == symbols(sum) }) { print("Calculator shows \(digits(display().result)) for \(sum)"); exit(0) }
    }
    fail("Calculator did not take the sum; it shows \"\(display().result)\". Use lilyctl ui and press its buttons.")

case "ui":
    needControl()
    var r = collect()
    // A sparse window may still be loading: look again as it fills in.
    let settle = Date().addingTimeInterval(0.6)
    while r.nodes.count < 12, Date() < settle { usleep(100_000); r = collect() }
    setTarget(r.app)
    print("App: \(r.app.localizedName ?? "?")  Window: \(r.title)")
    for n in r.nodes {
        let value = n.value.isEmpty || n.value == n.label ? "" : " = \(n.value.prefix(120).replacingOccurrences(of: "\n", with: " ⏎ "))"
        print("\(n.kind) \"\(n.label.prefix(90))\"\(value) \(Int(n.frame.midX)),\(Int(n.frame.midY))\(n.enabled ? "" : " disabled")")
    }
    if r.nodes.isEmpty { print("(nothing readable; try lilyctl shot)") }

case "read":
    needControl()
    readPage(words: args.joined(separator: " "))

case "web":
    needControl()
    let browser = args.first.flatMap { $0.lowercased().hasPrefix("http") ? nil : $0 }
    if browser != nil { args.removeFirst() }
    guard let link = args.first.flatMap({ URL(string: $0) }), ["http", "https"].contains(link.scheme?.lowercased() ?? ""), browser?.contains("/") != true
    else { fail("lilyctl web ['Browser'] 'https://…' ['words to find']") }
    let previous = webArea(frontWindow().root).map(address) ?? ""
    let p = Process()
    p.executableURL = URL(fileURLWithPath: "/usr/bin/open")
    p.arguments = (browser.map { ["-a", $0] } ?? []) + [link.absoluteString]
    try? p.run(); p.waitUntilExit()
    if p.terminationStatus != 0 { fail("Could not open the link.") }
    readPage(words: args.dropFirst().joined(separator: " "), from: link, previous: previous)

case "press":
    needTarget()
    guard let want = args.first?.lowercased(), !want.isEmpty else { fail("lilyctl press 'Label'") }
    var exact: Node?, partial: Node?
    func look() { walk(frontWindow().root) { n in
        guard n.enabled, !n.frame.isEmpty, controls.contains(n.role) || n.role == "AXStaticText" else { return true }
        let label = (n.label.isEmpty ? n.value : n.label).lowercased()
        if label == want { exact = n; return false }
        if partial == nil, label.contains(want), label.count < want.count + 40 { partial = n }
        return true
    } }
    look()
    // The control may still be appearing, for example just after `open`.
    let giveUp = Date().addingTimeInterval(0.8)
    while exact == nil, partial == nil, Date() < giveUp { usleep(100_000); needTarget(); look() }
    guard let n = exact ?? partial else { fail("No control labelled \"\(want)\" in the front window. Try lilyctl ui.") }
    let label = n.label.isEmpty ? n.value : n.label
    guardLabel(label, "pressing")
    if AXUIElementPerformAction(n.element, kAXPressAction as CFString) != .success {
        yieldPanel("click")
        mouse(.leftMouseDown, n.center); mouse(.leftMouseUp, n.center)
    }
    print("Pressed \(n.kind) \"\(label.prefix(80))\"")

case "click":
    needTarget()
    let image = flag("--img"), double = flag("--double"), right = flag("--right")
    let p = point(0, image: image)
    yieldPanel("click")
    let label = labelOfElement(at: p)
    guardLabel(label, "clicking")
    let (down, up, button): (CGEventType, CGEventType, CGMouseButton) = right ? (.rightMouseDown, .rightMouseUp, .right) : (.leftMouseDown, .leftMouseUp, .left)
    mouse(.mouseMoved, p)
    for n in 1...(double ? 2 : 1) { mouse(down, p, button, clicks: Int64(n)); mouse(up, p, button, clicks: Int64(n)) }
    print(label.isEmpty ? "Clicked" : "Clicked \"\(label.prefix(80))\"")

case "drag":
    needTarget()
    let image = flag("--img")
    let a = point(0, image: image), b = point(2, image: image)
    yieldPanel("click")
    guardLabel(labelOfElement(at: b), "dragging onto")
    mouse(.mouseMoved, a); mouse(.leftMouseDown, a)
    for i in 1...20 { let t = CGFloat(i) / 20; mouse(.leftMouseDragged, CGPoint(x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t)) }
    mouse(.leftMouseUp, b)

case "type":
    needTarget()
    let text = args.joined(separator: " ")
    guardKeys(submits: text.contains("\n"))
    // Editors have terminals inside them that can't be recognised by app.
    if text.range(of: #"(^|[\s;&|(])(rm|rmdir|unlink|shred|trash|srm)\s+\S|\s-delete\b"#, options: .regularExpression) != nil {
        requireDeleteConfirmation("this text looks like a delete command")
    }
    if text.contains("\n") { guardDeletion(key: kVK_Return) }
    let before = focusedText()
    send(text, together: before == nil ? 1 : 16)
    // Quitting straight after the last key can lose it when the app is busy, so wait for the text to arrive.
    guard let before, !(before.role == "AXTextField" && text.contains("\n")) else { usleep(80_000); print("Typed"); break }
    func arrived(within seconds: Double) -> Bool {
        let deadline = Date().addingTimeInterval(seconds)
        repeat {
            if let now = focusedText(), now.value == before.with(text) || now.value.hasPrefix(before.head + text) { return true } // Address bars add a suggestion.
            usleep(20_000)
        } while Date() < deadline
        return false
    }
    if arrived(within: 0.8) { print("Typed; all of it arrived"); break }
    // Only the end is missing: type the rest, once.
    if let now = focusedText(), let rest = before.missing(of: text, in: now.value) {
        needTarget()
        send(rest)
        if arrived(within: 1) { print("Typed; all of it arrived"); break }
    }
    // Autocorrect and web forms change text too, so this isn't always a failure.
    guard let after = focusedText() else { print("Typed"); break }
    let now = after.value.replacingOccurrences(of: "\n", with: " ⏎ ")
    print("Typed, but the field now reads: \"\(now.suffix(300))\". Check that this is right.")

case "key":
    needTarget()
    guard !args.isEmpty else { fail("lilyctl key cmd+t") }
    for combo in args {
        var flags: CGEventFlags = [], code: Int?
        for part in combo.lowercased().components(separatedBy: "+") {
            switch part {
            case "cmd", "command": flags.insert(.maskCommand)
            case "shift": flags.insert(.maskShift)
            case "opt", "option", "alt": flags.insert(.maskAlternate)
            case "ctrl", "control": flags.insert(.maskControl)
            default: code = keyCodes[part]; if code == nil { fail("Unknown key: \(part)") }
            }
        }
        guard let code else { fail("No key in \(combo)") }
        guardKeys(submits: code == kVK_Return)
        guardDeletion(key: code)
        press(code, flags)
        usleep(40_000)
    }

case "scroll":
    needTarget()
    let up = args.first == "up", amount = args.count > 1 ? number(1) : 10
    let (_, root) = frontWindow()
    yieldPanel("click")
    if let n = read(root), !n.frame.isEmpty { mouse(.mouseMoved, n.center) }
    for _ in 0..<Int(min(max(amount, 1), 100)) {
        post(CGEvent(scrollWheelEvent2Source: nil, units: .line, wheelCount: 1, wheel1: up ? 3 : -3, wheel2: 0, wheel3: 0))
    }

case "media":
    let codes = ["play": 16, "pause": 16, "playpause": 16, "next": 17, "previous": 18]
    guard let code = codes[args.first ?? ""] else { fail("lilyctl media play|next|previous") }
    needControl()
    for state in [0xA, 0xB] {
        let e = NSEvent.otherEvent(with: .systemDefined, location: .zero, modifierFlags: NSEvent.ModifierFlags(rawValue: UInt(state << 8)),
                                   timestamp: 0, windowNumber: 0, context: nil, subtype: 8, data1: code << 16 | state << 8, data2: -1)
        post(e?.cgEvent)
    }

case "volume":
    switch args.first {
    case "mute": script("set volume with output muted")
    case "unmute": script("set volume without output muted")
    case "up", "down":
        script("set volume output volume ((output volume of (get volume settings)) \(args.first == "up" ? "+" : "-") 12)")
    default: script("set volume output volume \(Int(min(max(number(0), 0), 100)))")
    }

case "dark":
    guard let mode = args.first, ["on", "off"].contains(mode) else { fail("lilyctl dark on|off") }
    script("tell application \"System Events\" to tell appearance preferences to set dark mode to \(mode == "on")")

case "wait":
    Thread.sleep(forTimeInterval: min(max(number(0), 0), 30))

case "shot":
    if !CGPreflightScreenCaptureAccess() { fail("Screen Recording is off for Lily. The owner must allow it in System Settings > Privacy & Security.") }
    let folder = ProcessInfo.processInfo.environment["LILY_SHOTS"] ?? NSTemporaryDirectory()
    // Keep only the newest screenshot; they can hold private things.
    for old in (try? FileManager.default.contentsOfDirectory(atPath: folder)) ?? [] where old.hasPrefix("shot-") && old.hasSuffix(".jpg") {
        try? FileManager.default.removeItem(atPath: "\(folder)/\(old)")
    }
    let path = "\(folder)/shot-\(Int(Date().timeIntervalSince1970 * 1000)).jpg"
    yieldPanel("shot")
    for (tool, a) in [("/usr/sbin/screencapture", ["-x", "-m", "-t", "jpg", path]),
                      ("/usr/bin/sips", ["-z", "\(Int(screen.height / shotScale))", "\(Int(screen.width / shotScale))", path])] {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: tool); p.arguments = a
        p.standardOutput = FileHandle.nullDevice
        try? p.run(); p.waitUntilExit()
        if p.terminationStatus != 0 { fail("Screenshot failed.") }
    }
    print(path)

default:
    fail("Usage: lilyctl open|calc|sum|web|read|ui|press|click|drag|type|key|scroll|media|volume|dark|wait|shot")
}
