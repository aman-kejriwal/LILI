@preconcurrency import AVFoundation
@preconcurrency import Speech

/// Microphone to text (Apple's recogniser, on this Mac when the language supports it) and text to speech.
@MainActor final class Voice: NSObject, AVSpeechSynthesizerDelegate {
    var onPartial: ((String) -> Void)?
    var onFinal: ((String) -> Void)?
    var onProblem: ((String) -> Void)?
    var onSpoken: (() -> Void)?

    private var engine: AVAudioEngine?
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var task: SFSpeechRecognitionTask?
    private var silence: Timer?
    private var heard = ""
    private var session = 0
    private let speaker = AVSpeechSynthesizer()

    override init() {
        super.init()
        speaker.delegate = self
    }

    func listen() {
        cancel()
        stopSpeaking()
        session += 1
        let mine = session
        SFSpeechRecognizer.requestAuthorization { @Sendable status in
            AVCaptureDevice.requestAccess(for: .audio) { @Sendable mic in
                DispatchQueue.main.async { MainActor.assumeIsolated {
                    guard self.session == mine else { return }
                    guard status == .authorized, mic else {
                        self.onProblem?("Allow Microphone and Speech Recognition for Lily in System Settings › Privacy & Security.")
                        return
                    }
                    self.begin(mine)
                } }
            }
        }
    }

    private func begin(_ mine: Int) {
        guard let recognizer = SFSpeechRecognizer() ?? SFSpeechRecognizer(locale: Locale(identifier: "en-US")),
              recognizer.isAvailable else {
            onProblem?("Speech recognition isn't available right now. You can type instead."); return
        }
        let r = SFSpeechAudioBufferRecognitionRequest()
        r.shouldReportPartialResults = true
        r.requiresOnDeviceRecognition = recognizer.supportsOnDeviceRecognition
        let e = AVAudioEngine()
        let format = e.inputNode.outputFormat(forBus: 0)
        guard format.sampleRate > 0, format.channelCount > 0 else { onProblem?("No microphone found."); return }
        e.inputNode.installTap(onBus: 0, bufferSize: 1024, format: format) { @Sendable buffer, _ in r.append(buffer) }
        do { e.prepare(); try e.start() } catch {
            e.inputNode.removeTap(onBus: 0)
            onProblem?("The microphone could not start: \(error.localizedDescription)"); return
        }
        engine = e; request = r; heard = ""
        task = recognizer.recognitionTask(with: r) { @Sendable [weak self] result, error in
            let text = result?.bestTranscription.formattedString
            let final = result?.isFinal ?? false
            let failure = error?.localizedDescription
            DispatchQueue.main.async { MainActor.assumeIsolated {
                guard let self, self.session == mine else { return }
                if let text, !text.isEmpty {
                    self.heard = text
                    self.onPartial?(text)
                    self.wait(Self.pause(after: text))
                }
                if final { self.finish() } else if let failure {
                    if self.heard.isEmpty { self.cancel(); self.onProblem?("Couldn't hear that. \(failure)") } else { self.finish() }
                }
            } }
        }
        wait(7)
    }

    /// How long a silence means "done": short for a complete simple command, long when the sentence is clearly unfinished.
    static func pause(after text: String) -> Double {
        if Instant.parse(text) != nil { return 0.6 }
        let last = text.lowercased().split(separator: " ").last.map(String.init) ?? ""
        return unfinished.contains(last) ? 1.6 : 1.0
    }
    private static let unfinished: Set<String> = ["and", "then", "to", "the", "a", "an", "for", "with", "in", "on", "of", "my", "or", "but",
                                                  "called", "saying", "um", "uh"]

    /// Ends the utterance after a pause.
    private func wait(_ seconds: Double) {
        silence?.invalidate()
        silence = Timer.scheduledTimer(withTimeInterval: seconds, repeats: false) { @Sendable [weak self] _ in
            MainActor.assumeIsolated { self?.finish() }
        }
    }

    func finish() {
        let text = heard
        cancel()
        onFinal?(text)
    }

    func cancel() {
        session += 1
        silence?.invalidate(); silence = nil
        engine?.inputNode.removeTap(onBus: 0)
        engine?.stop(); engine = nil
        request?.endAudio(); request = nil
        task?.cancel(); task = nil
        heard = ""
    }

    func speak(_ text: String) {
        let u = AVSpeechUtterance(string: text)
        u.rate = 0.54
        speaker.speak(u)
    }

    func stopSpeaking() { speaker.stopSpeaking(at: .immediate) }

    nonisolated func speechSynthesizer(_ s: AVSpeechSynthesizer, didFinish u: AVSpeechUtterance) {
        DispatchQueue.main.async { MainActor.assumeIsolated { self.onSpoken?() } }
    }
}
