import SwiftUI

extension Color {
    init(hex: UInt32) {
        self.init(red: Double(hex >> 16 & 255) / 255, green: Double(hex >> 8 & 255) / 255, blue: Double(hex & 255) / 255)
    }
    static let ink = Color(hex: 0x172942), blue1 = Color(hex: 0x126BEB), blue2 = Color(hex: 0x2459E0), blue3 = Color(hex: 0x2E3BC7)
    static let red1 = Color(hex: 0xD92B3B), red2 = Color(hex: 0xB8142B)
}

struct PanelView: View {
    @ObservedObject var agent: Agent
    var onClose: () -> Void
    @State private var draft = ""
    private let tick = Timer.publish(every: 2, on: .main, in: .common).autoconnect()

    private var asksAtStart: Bool { !agent.askedAtStart && agent.phase == .idle }

    private var title: String {
        if !agent.approvals.isEmpty { return "Allow this?" }
        if asksAtStart { return "Before we start" }
        switch agent.phase {
        case .listening: return "Listening"
        case .working: return "Working"
        case .idle:
            if !agent.problem.isEmpty { return "Something's wrong" }
            return agent.reply.isEmpty ? "Ready when you are" : "Done"
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            header
            Bloom(active: agent.phase != .idle).padding(.top, 4)
            Text(title).font(.system(size: 26, weight: .bold)).kerning(-0.7).padding(.top, 10)
            content.frame(maxHeight: .infinity, alignment: .top).padding(.top, 8)
            if !asksAtStart, !agent.canControl || !agent.canSee { setup.padding(.bottom, 12) }
            footer
        }
        .foregroundStyle(Color.ink)
        .padding(.horizontal, 20).padding(.top, 14).padding(.bottom, 18)
        .frame(width: 340, height: 560)
        .background(LinearGradient(colors: [Color(hex: 0xE0F0FF), Color(hex: 0xFAFCFF)], startPoint: .top, endPoint: .bottom))
        .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
        .environment(\.colorScheme, .light)
        .onReceive(tick) { _ in agent.refreshPermissions() }
    }

    private var header: some View {
        HStack(spacing: 14) {
            Text("Lily").font(.system(size: 17, weight: .bold)).kerning(-0.3)
            Spacer()
            Button { agent.reset() } label: { Image(systemName: "square.and.pencil") }
                .help("New conversation").accessibilityLabel("New conversation")
            Menu {
                Toggle("Only ask before deleting", isOn: $agent.fullAccess)
                Toggle("Speak replies", isOn: $agent.speaks)
                Toggle("Keep listening after each reply", isOn: $agent.keepsListening)
                Divider()
                Button("Quit Lily") { NSApp.terminate(nil) }
            } label: { Image(systemName: "gearshape") }
                .menuStyle(.button).menuIndicator(.hidden).fixedSize().accessibilityLabel("Settings")
            Button(action: onClose) { Image(systemName: "xmark") }
                .help("Hide").accessibilityLabel("Hide")
        }
        .buttonStyle(.plain).font(.system(size: 14, weight: .medium))
    }

    @ViewBuilder private var content: some View {
        if let a = agent.approvals.first {
            ApprovalCard(approval: a) { allow, rest in agent.decide(a, allow: allow, restOfTask: rest) }
        } else if asksAtStart {
            StartCard(decide: agent.answerStart)
        } else {
            ScrollView {
                VStack(spacing: 10) {
                    if !agent.heard.isEmpty {
                        Text("“\(agent.heard)”").foregroundStyle(Color.ink.opacity(0.6))
                    }
                    if !agent.problem.isEmpty {
                        Text(agent.problem).foregroundStyle(Color.red2)
                    } else if !agent.reply.isEmpty {
                        Text(agent.reply)
                    } else if !agent.step.isEmpty {
                        Text(agent.step)
                    } else if agent.phase == .idle {
                        Text("Say what you want done, such as “open Spotify and play some jazz”.").foregroundStyle(Color.ink.opacity(0.73))
                    }
                }
                .font(.system(size: 14)).lineSpacing(3).multilineTextAlignment(.center)
                .textSelection(.enabled).frame(maxWidth: .infinity)
            }
        }
    }

    private var setup: some View {
        VStack(spacing: 8) {
            if !agent.canControl { SetupRow(name: "Accessibility", use: "to click and type", action: agent.requestControl) }
            if !agent.canSee { SetupRow(name: "Screen Recording", use: "to see your screen", action: agent.requestSight) }
        }
    }

    private var footer: some View {
        VStack(spacing: 10) {
            TextField("Or type a command", text: $draft)
                .textFieldStyle(.plain).font(.system(size: 14))
                .padding(.horizontal, 14).frame(height: 38)
                .background(Color.white, in: Capsule())
                .overlay(Capsule().stroke(Color.ink.opacity(0.12)))
                .disabled(agent.phase == .working)
                .onSubmit {
                    let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !text.isEmpty else { return }
                    draft = ""
                    agent.run(text)
                }
            Button(action: agent.toggle) {
                Label(agent.phase == .idle ? "Talk" : agent.phase == .listening ? "Send now" : "Stop",
                      systemImage: agent.phase == .idle ? "waveform" : agent.phase == .listening ? "arrow.up" : "stop.fill")
                    .font(.system(size: 16, weight: .semibold)).foregroundStyle(.white)
                    .frame(maxWidth: .infinity).frame(height: 50)
                    .background(LinearGradient(colors: agent.phase == .working ? [.red1, .red2] : [.blue1, .blue2, .blue3],
                                               startPoint: .topLeading, endPoint: .bottomTrailing), in: Capsule())
                    .contentShape(Capsule())
            }
            .buttonStyle(.plain)
            Text("Press ⌃⌥S from any app").font(.system(size: 12)).foregroundStyle(Color.ink.opacity(0.65))
        }
    }
}

struct SetupRow: View {
    let name: String, use: String
    let action: () -> Void
    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 1) {
                Text(name).font(.system(size: 13, weight: .semibold))
                Text(use).font(.system(size: 12)).foregroundStyle(Color.ink.opacity(0.65))
            }
            Spacer()
            Button("Allow…", action: action).buttonStyle(.plain).font(.system(size: 13, weight: .semibold)).foregroundStyle(Color.blue2)
        }
        .padding(.horizontal, 14).padding(.vertical, 8)
        .background(Color.white.opacity(0.8), in: RoundedRectangle(cornerRadius: 14))
    }
}

struct StartCard: View {
    let decide: (_ allowEverything: Bool) -> Void
    var body: some View {
        VStack(spacing: 10) {
            Text("Let Lily finish tasks without asking, including sending and buying? Lily still asks before anything that could delete files.")
                .font(.system(size: 14)).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            Button("Allow everything") { decide(true) }.foregroundStyle(.white)
                .frame(maxWidth: .infinity).frame(height: 38).background(Color.blue2, in: Capsule())
            Button("Ask me about risky steps") { decide(false) }
                .frame(maxWidth: .infinity).frame(height: 34).background(Color.white, in: Capsule())
        }
        .font(.system(size: 13, weight: .semibold)).buttonStyle(.plain)
    }
}

struct ApprovalCard: View {
    let approval: Agent.Approval
    let decide: (_ allow: Bool, _ restOfTask: Bool) -> Void
    var body: some View {
        VStack(spacing: 10) {
            if approval.mayDelete {
                Text("This could delete or change files").font(.system(size: 13, weight: .semibold)).foregroundStyle(Color.red2)
            }
            Text(approval.why).font(.system(size: 14)).multilineTextAlignment(.center).lineLimit(approval.preview == nil ? 2 : 1)
            ScrollView {
                if let preview = approval.preview {
                    Text(preview).font(.system(size: 12)).textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading).padding([.horizontal, .top], 10)
                }
                Text(approval.detail).font(.system(size: 12, design: .monospaced)).textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading).padding(10)
            }
            .frame(maxHeight: approval.preview == nil ? 90 : 120).background(Color.white, in: RoundedRectangle(cornerRadius: 12))
            HStack(spacing: 10) {
                Button("Don't allow") { decide(false, false) }
                    .frame(maxWidth: .infinity).frame(height: 34).background(Color.white, in: Capsule())
                Button("Allow") { decide(true, false) }.foregroundStyle(.white)
                    .frame(maxWidth: .infinity).frame(height: 34).background(Color.blue2, in: Capsule())
            }
            .font(.system(size: 13, weight: .semibold))
            if !approval.mayDelete {
                Button("Allow everything for this task") { decide(true, true) }
                    .font(.system(size: 12)).foregroundStyle(Color.blue2)
            }
        }
        .buttonStyle(.plain)
    }
}

struct Bloom: View {
    let active: Bool
    @Environment(\.accessibilityReduceMotion) private var still
    private static let hero = Bundle.main.image(forResource: "hero") ?? NSImage()
    var body: some View {
        TimelineView(.animation(minimumInterval: 1 / 30, paused: still || !active)) { t in
            let breath = still || !active ? 0 : sin(t.date.timeIntervalSinceReferenceDate * 2 * .pi / 3.4)
            Image(nsImage: Self.hero).resizable().scaledToFit().frame(width: 116, height: 116).clipShape(Circle())
                .shadow(color: Color(hex: 0x174AAE).opacity(active ? 0.4 + 0.12 * breath : 0.25), radius: active ? 18 : 10, y: 5)
                .scaleEffect(active ? 1.03 + 0.025 * breath : 1).offset(y: breath * 4)
        }
        .frame(height: 132).accessibilityHidden(true)
    }
}
