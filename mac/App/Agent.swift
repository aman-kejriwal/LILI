import AppKit
import ApplicationServices
import AVFoundation
import Speech

@MainActor final class Agent: ObservableObject {
    enum Phase { case idle, listening, working }
    struct Approval: Identifiable {
        let id: String, tool: String, input: [String: Any]
        /// True when this might delete something, so only a click on this very card allows it.
        @MainActor var mayDelete: Bool { !Policy.cannotDelete(tool: tool, input: input, shotFolder: Engine.shots.path) }
        /// What a removal would take away, read from the disk rather than from Claude.
        let preview: String?
        init(id: String, tool: String, input: [String: Any]) {
            self.id = id; self.tool = tool; self.input = input
            let command = input["command"] as? String ?? ""
            preview = DeletePreview.isRemoval(command) ? DeletePreview.targets(command).map(DeletePreview.describe) ?? "Lily can't tell what this would delete." : nil
        }
        var why: String { input["description"] as? String ?? "Use \(tool)" }
        var detail: String { input["command"] as? String ?? input["file_path"] as? String ?? "\(input)" }
    }

    @Published var phase = Phase.idle
    @Published var heard = ""
    @Published var reply = ""
    @Published var step = ""
    @Published var problem = ""
    @Published var approvals: [Approval] = []
    @Published var canControl = AXIsProcessTrusted()
    @Published var canSee = CGPreflightScreenCaptureAccess()
    @Published var speaks = UserDefaults.standard.object(forKey: "speaks") as? Bool ?? true {
        didSet { UserDefaults.standard.set(speaks, forKey: "speaks"); if !speaks { voice.stopSpeaking() } }
    }
    @Published var keepsListening = UserDefaults.standard.bool(forKey: "keepsListening") {
        didSet { UserDefaults.standard.set(keepsListening, forKey: "keepsListening") }
    }

    /// The owner's answer to the question shown at every launch. Yes means no Allow cards until Lily quits,
    /// except for anything that might delete files. Deliberately not saved: it covers sending and buying too.
    @Published var askedAtStart = false
    @Published var fullAccess = false {
        didSet {
            if fullAccess { allowWaiting() }
        }
    }

    /// Lets the window give up keyboard focus so typed keys reach the user's app.
    /// Returns whether it had focus to give up.
    var onWork: (() -> Bool)?
    private let engine = Engine()
    private let voice = Voice()
    private let instant = InstantRunner()
    private var instantRunning = false
    /// Instant commands Claude hasn't heard about, so "now close it" still makes sense to it.
    private var untold: [String] = []
    private var allowAll = false
    private var stopping = false
    private var turn = 0

    init() {
        engine.onEvent = { [weak self] in self?.handle($0) }
        voice.onPartial = { [weak self] in self?.heard = $0 }
        voice.onFinal = { [weak self] text in
            guard let self else { return }
            self.phase = .idle
            if !text.isEmpty { self.run(text) }
        }
        voice.onProblem = { [weak self] in self?.phase = .idle; self?.problem = $0 }
        voice.onSpoken = { [weak self] in self?.continueListening() }
        engine.start()
    }

    /// The talk button and the hotkey.
    func toggle() {
        switch phase {
        case .idle: listen()
        case .listening: voice.finish()
        case .working: stop()
        }
    }

    func listen() {
        guard phase == .idle else { return }
        heard = ""; reply = ""; problem = ""; step = ""
        phase = .listening
        voice.listen()
    }

    func run(_ text: String) {
        guard phase != .working else { return }
        voice.cancel(); voice.stopSpeaking()
        turn += 1
        heard = text; reply = ""; problem = ""; step = ""
        allowAll = false; stopping = false
        phase = .working
        let hadFocus = onWork?() ?? false
        let front = NSWorkspace.shared.frontmostApplication
        try? "\(front?.processIdentifier ?? 0)".write(to: Engine.target, atomically: true, encoding: .utf8)
        guard let command = Instant.parse(text) else { askClaude(text); return }
        instantRunning = true
        let mine = turn
        // Give keyboard focus a moment to return to the user's app.
        DispatchQueue.main.asyncAfter(deadline: .now() + (hadFocus ? 0.1 : 0)) {
            guard self.turn == mine, self.instantRunning else { return }
            self.instant.start(command) { completed, failure in
                self.instantRunning = false
                self.untold += command.steps.prefix(completed).map(\.done)
                if let failure {
                    self.askClaude(text, note: "Lily tried this itself; the next step failed: \(failure.prefix(300))")
                } else {
                    self.handle(.finished(text: command.reply, isError: false))
                }
            }
        }
    }

    private func askClaude(_ text: String, note: String? = nil) {
        var lines = ["[Front app: \(NSWorkspace.shared.frontmostApplication?.localizedName ?? "none")]"]
        if !untold.isEmpty { lines.append("[Already done, don't repeat: \(untold.suffix(10).joined(separator: "; "))]") }
        if let note { lines.append("[\(note)]") }
        untold = []
        engine.ask((lines + [text]).joined(separator: "\n"))
    }

    func stop() {
        voice.cancel(); voice.stopSpeaking()
        guard phase == .working else { phase = .idle; return }
        if instantRunning {
            instant.cancel(); instantRunning = false
            phase = .idle; reply = "Stopped."
            return
        }
        stopping = true
        approvals.forEach { engine.answer(id: $0.id, input: $0.input, allow: false) }
        approvals = []
        engine.interrupt()
        let mine = turn
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
            guard self.turn == mine, self.phase == .working else { return }
            self.reset()
            self.reply = "Stopped."
        }
    }

    /// New conversation, or recovery from a stuck one.
    func reset() {
        voice.cancel(); voice.stopSpeaking()
        turn += 1
        instant.cancel(); instantRunning = false; untold = []
        engine.shutdown()
        approvals = []; heard = ""; reply = ""; step = ""; problem = ""
        phase = .idle
        engine.start()
    }

    func quit() { voice.cancel(); instant.cancel(); engine.shutdown() }

    func decide(_ a: Approval, allow: Bool, restOfTask: Bool = false) {
        approvals.removeAll { $0.id == a.id }
        engine.answer(id: a.id, input: a.input, allow: allow)
        guard allow, restOfTask else { return }
        allowAll = true
        allowWaiting()
    }

    /// Lets through the waiting cards that can't delete anything.
    private func allowWaiting() {
        approvals.filter { !$0.mayDelete }.forEach { engine.answer(id: $0.id, input: $0.input, allow: true) }
        approvals.removeAll { !$0.mayDelete }
    }

    func refreshPermissions() {
        let control = AXIsProcessTrusted(), see = CGPreflightScreenCaptureAccess()
        if control != canControl { canControl = control }
        if see != canSee { canSee = see }
    }

    func answerStart(allowEverything: Bool) {
        askedAtStart = true
        fullAccess = allowEverything
        requestMissing()
    }

    /// Asks macOS for everything Lily uses that isn't allowed yet. macOS skips what was already answered.
    private func requestMissing() {
        SFSpeechRecognizer.requestAuthorization { @Sendable _ in
            AVCaptureDevice.requestAccess(for: .audio) { @Sendable _ in
                // For dark mode. This call waits for the answer, so it must stay off the main thread.
                DispatchQueue.global().async {
                    let open = Process()
                    open.executableURL = URL(fileURLWithPath: "/usr/bin/open")
                    open.arguments = ["-gjb", "com.apple.systemevents"]
                    try? open.run(); open.waitUntilExit()
                    let events = NSAppleEventDescriptor(bundleIdentifier: "com.apple.systemevents")
                    _ = AEDeterminePermissionToAutomateTarget(events.aeDesc, typeWildCard, typeWildCard, true)
                    DispatchQueue.main.async { MainActor.assumeIsolated {
                        if !AXIsProcessTrusted() { self.requestControl() }
                        if !CGPreflightScreenCaptureAccess() { self.requestSight() }
                    } }
                }
            }
        }
    }

    func requestControl() {
        AXIsProcessTrustedWithOptions(["AXTrustedCheckOptionPrompt": true] as CFDictionary)
    }

    func requestSight() { CGRequestScreenCaptureAccess() }

    private func handle(_ event: Engine.Event) {
        switch event {
        case .messageStart: reply = ""
        case .text(let t): if !stopping { reply += t }
        case .tool(let name): step = name
        case .approval(let id, let tool, let input):
            if stopping { engine.answer(id: id, input: input, allow: false) }
            else {
                let a = Approval(id: id, tool: tool, input: input)
                if allowAll || fullAccess, !a.mayDelete { engine.answer(id: id, input: input, allow: true) } else { approvals.append(a) }
            }
        case .approvalCancelled(let id): approvals.removeAll { $0.id == id }
        case .finished(let text, let isError):
            guard phase == .working else { return }
            phase = .idle; step = ""; approvals = []; allowAll = false
            if stopping { reply = "Stopped."; return }
            if isError {
                reply = ""
                problem = text.isEmpty ? "Claude Code couldn't finish that." : text
                return
            }
            reply = text
            if speaks, !text.isEmpty { voice.speak(text) } else { continueListening() }
        case .exited(let why):
            if instantRunning { return } // Claude restarts on the next request that needs it.
            phase = .idle; step = ""; approvals = []
            problem = why
        }
    }

    private func continueListening() {
        if keepsListening, phase == .idle, problem.isEmpty { listen() }
    }
}
