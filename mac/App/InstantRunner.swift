import Foundation

/// Runs the steps of an instant command one after another.
@MainActor final class InstantRunner {
    private var process: Process?
    private var run = 0

    /// `finished` gets how many steps worked, and what went wrong if not all did.
    func start(_ command: Instant, finished: @escaping (_ completed: Int, _ failure: String?) -> Void) {
        run += 1
        next(command.steps, 0, run, finished)
    }

    func cancel() { run += 1; process?.terminate(); process = nil }

    private func next(_ steps: [Instant.Step], _ i: Int, _ mine: Int, _ finished: @escaping (Int, String?) -> Void) {
        guard i < steps.count else { process = nil; finished(i, nil); return }
        let p = Process(), errors = Pipe()
        p.executableURL = steps[i].tool == "lilyctl"
            ? Bundle.main.executableURL!.deletingLastPathComponent().appendingPathComponent("lilyctl")
            : URL(fileURLWithPath: "/usr/bin/open")
        p.arguments = steps[i].args
        var env = ProcessInfo.processInfo.environment
        env["LILY_TARGET"] = Engine.target.path
        p.environment = env
        p.standardOutput = FileHandle.nullDevice
        p.standardError = errors
        p.terminationHandler = { @Sendable p in
            // Messages are a line or two, so they always fit in the pipe.
            let said = String(decoding: errors.fileHandleForReading.availableData, as: UTF8.self)
            let ok = p.terminationStatus == 0
            DispatchQueue.main.async { MainActor.assumeIsolated {
                guard self.run == mine else { return }
                if ok { self.next(steps, i + 1, mine, finished) } else { self.process = nil; finished(i, said) }
            } }
        }
        process = p
        do { try p.run() } catch { process = nil; finished(i, error.localizedDescription) }
    }
}
