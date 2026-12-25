import AppKit
import Carbon.HIToolbox
import SwiftUI

/// Floats above other apps and takes typing without making Lily the front app,
/// so "type hello here" still lands in the app the user is looking at.
final class Panel: NSPanel {
    override var canBecomeKey: Bool { true }
}

@MainActor final class AppDelegate: NSObject, NSApplicationDelegate {
    private var agent: Agent!
    private var panel: Panel!
    private var item: NSStatusItem!
    private var hotKey: EventHotKeyRef?
    private var yields = 0

    func applicationDidFinishLaunching(_ n: Notification) {
        agent = Agent()
        panel = Panel(contentRect: NSRect(x: 0, y: 0, width: 340, height: 560),
                      styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        panel.level = .floating
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = true
        panel.isMovableByWindowBackground = true
        panel.hidesOnDeactivate = false
        panel.contentView = NSHostingView(rootView: PanelView(agent: agent) { [weak self] in self?.panel.orderOut(nil) })
        if let s = NSScreen.main?.visibleFrame { panel.setFrameTopLeftPoint(NSPoint(x: s.maxX - 356, y: s.maxY - 16)) }
        show()

        agent.onWork = { [weak self] in
            guard let self, self.panel.isKeyWindow else { return false }
            self.panel.orderOut(nil)
            self.panel.orderFrontRegardless()
            return true
        }

        item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        item.button?.image = NSImage(systemSymbolName: "waveform.circle.fill", accessibilityDescription: "Lily")
        item.button?.target = self
        item.button?.action = #selector(togglePanel)

        registerHotKey()
        DistributedNotificationCenter.default().addObserver(
            self, selector: #selector(yield(_:)), name: Notification.Name("com.lily.mac.yield"), object: nil,
            suspensionBehavior: .deliverImmediately)
    }

    func applicationShouldHandleReopen(_ a: NSApplication, hasVisibleWindows: Bool) -> Bool { show(); return false }
    func applicationWillTerminate(_ n: Notification) { agent.quit() }

    private func show() { panel.orderFrontRegardless() }
    @objc private func togglePanel() { panel.isVisible ? panel.orderOut(nil) : show() }

    /// The helper is about to click or take a screenshot: get out of its way for a moment.
    @objc private func yield(_ n: Notification) {
        yields += 1
        let mine = yields
        panel.ignoresMouseEvents = true
        if n.object as? String == "shot" { panel.alphaValue = 0 }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.7) {
            guard self.yields == mine else { return }
            self.panel.ignoresMouseEvents = false
            self.panel.alphaValue = 1
        }
    }

    private func registerHotKey() {
        var spec = EventTypeSpec(eventClass: OSType(kEventClassKeyboard), eventKind: UInt32(kEventHotKeyPressed))
        InstallEventHandler(GetApplicationEventTarget(), { _, _, me in
            let app = Unmanaged<AppDelegate>.fromOpaque(me!).takeUnretainedValue()
            MainActor.assumeIsolated { app.show(); app.agent.toggle() }
            return noErr
        }, 1, &spec, Unmanaged.passUnretained(self).toOpaque(), nil)
        RegisterEventHotKey(UInt32(kVK_ANSI_S), UInt32(controlKey | optionKey),
                            EventHotKeyID(signature: 0x4C494C59, id: 1), GetApplicationEventTarget(), 0, &hotKey)
    }
}

MainActor.assumeIsolated {
    let app = NSApplication.shared
    let delegate = AppDelegate()
    app.delegate = delegate
    app.setActivationPolicy(.accessory)
    withExtendedLifetime(delegate) { app.run() }
}
