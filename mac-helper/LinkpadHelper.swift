import AppKit
import ApplicationServices
import CoreGraphics
import Foundation
import Network

// MARK: - Protocol Models

private struct IncomingPacket: Decodable {
    let t: String        // "s" = scroll, "p" = ping, "c" = center cursor, "m" = absolute cursor move
    let p: String?       // "b" began, "c" changed, "e" ended, "x" cancel
    let dx: Double?
    let dy: Double?
    let vx: Double?
    let vy: Double?
    let x: Double?
    let y: Double?
}

// MARK: - Native Trackpad Scroll Engine (120 Hz CGEvent)

final class NativeTrackpadScroller: @unchecked Sendable {
    private let queue = DispatchQueue(label: "com.btremote.linkpad.scroller", qos: .userInteractive)
    private var momentumTimer: DispatchSourceTimer?
    private var vx: Double = 0
    private var vy: Double = 0
    private var residualX: Double = 0
    private var residualY: Double = 0
    private var momentumActive = false
    private var scrollActive = false
    private var lastMomentumTime: CFAbsoluteTime = 0

    var invertDirection: Bool = false

    func handleScroll(phase: String, dx: Double, dy: Double, vx: Double, vy: Double) {
        queue.async { [weak self] in
            self?.processOnQueue(phase: phase, dx: dx, dy: dy, vx: vx, vy: vy)
        }
    }

    func stopAll() {
        queue.async { [weak self] in
            self?.stopMomentumOnQueue(sendEndEvent: true)
            if self?.scrollActive == true {
                self?.scrollActive = false
                self?.postEvent(dx: 0, dy: 0, scrollPhase: 4, momentumPhase: 0)
            }
        }
    }

    private func processOnQueue(phase: String, dx: Double, dy: Double, vx: Double, vy: Double) {
        let sign: Double = invertDirection ? -1.0 : 1.0
        switch phase {
        case "x":
            // Finger touch-down catches active momentum immediately
            stopMomentumOnQueue(sendEndEvent: true)

        case "b":
            stopMomentumOnQueue(sendEndEvent: true)
            residualX = 0
            residualY = 0
            scrollActive = true
            // CGScrollPhase.began = 1
            postEvent(dx: 0, dy: 0, scrollPhase: 1, momentumPhase: 0)

        case "c":
            if !scrollActive {
                stopMomentumOnQueue(sendEndEvent: true)
                scrollActive = true
                postEvent(dx: 0, dy: 0, scrollPhase: 1, momentumPhase: 0)
            }
            let sdx = dx * sign
            let sdy = dy * sign
            // CGScrollPhase.changed = 2
            postEvent(dx: sdx, dy: sdy, scrollPhase: 2, momentumPhase: 0)

        case "e":
            if scrollActive {
                scrollActive = false
                // CGScrollPhase.ended = 4
                postEvent(dx: 0, dy: 0, scrollPhase: 4, momentumPhase: 0)
            }
            let svx = vx * sign
            let svy = vy * sign
            let speed = hypot(svx, svy)
            if speed >= 85.0 {
                startMomentumOnQueue(vx: svx, vy: svy)
            }

        default:
            break
        }
    }

    private func startMomentumOnQueue(vx: Double, vy: Double) {
        stopMomentumOnQueue(sendEndEvent: false)
        self.vx = max(-5500.0, min(5500.0, vx))
        self.vy = max(-5500.0, min(5500.0, vy))
        self.residualX = 0
        self.residualY = 0
        self.momentumActive = true
        self.lastMomentumTime = CFAbsoluteTimeGetCurrent()

        // First momentum frame: CGMomentumScrollPhase.begin = 1
        let dtInit = 1.0 / 120.0
        postEvent(dx: self.vx * dtInit, dy: self.vy * dtInit, scrollPhase: 0, momentumPhase: 1)

        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + .microseconds(8333), repeating: .microseconds(8333), leeway: .milliseconds(1))
        timer.setEventHandler { [weak self] in
            self?.stepMomentumOnQueue()
        }
        momentumTimer = timer
        timer.resume()
    }

    private func stepMomentumOnQueue() {
        guard momentumActive else { return }
        let now = CFAbsoluteTimeGetCurrent()
        let dt = min(0.03, max(0.002, now - lastMomentumTime))
        lastMomentumTime = now

        // Apple-like smooth exponential friction (tau ≈ 0.30s)
        let decay = exp(-dt / 0.30)
        let nextVx = vx * decay
        let nextVy = vy * decay
        let stepDx = 0.5 * (vx + nextVx) * dt
        let stepDy = 0.5 * (vy + nextVy) * dt
        vx = nextVx
        vy = nextVy

        if hypot(vx, vy) < 18.0 {
            stopMomentumOnQueue(sendEndEvent: true)
            return
        }

        // CGMomentumScrollPhase.continue = 2
        postEvent(dx: stepDx, dy: stepDy, scrollPhase: 0, momentumPhase: 2)
    }

    private func stopMomentumOnQueue(sendEndEvent: Bool) {
        momentumTimer?.cancel()
        momentumTimer = nil
        if momentumActive && sendEndEvent {
            momentumActive = false
            // CGMomentumScrollPhase.end = 3
            postEvent(dx: 0, dy: 0, scrollPhase: 0, momentumPhase: 3)
        } else {
            momentumActive = false
        }
        vx = 0
        vy = 0
    }

    private func postEvent(dx: Double, dy: Double, scrollPhase: Int64, momentumPhase: Int64) {
        // Accumulate fractional pixel residuals for integer wheel1/wheel2 while sending exact floats in point/fixed fields
        residualX += dx
        residualY += dy
        let intX = Int32(residualX.rounded(.towardZero))
        let intY = Int32(residualY.rounded(.towardZero))
        residualX -= Double(intX)
        residualY -= Double(intY)

        if scrollPhase == 2 && intX == 0 && intY == 0 && abs(dx) < 0.05 && abs(dy) < 0.05 {
            return
        }

        guard let event = CGEvent(
            scrollWheelEvent2Source: nil,
            units: .pixel,
            wheelCount: 2,
            wheel1: intY,
            wheel2: intX,
            wheel3: 0
        ) else { return }

        event.setIntegerValueField(.scrollWheelEventIsContinuous, value: 1)
        event.setDoubleValueField(.scrollWheelEventPointDeltaAxis1, value: dy)
        event.setDoubleValueField(.scrollWheelEventPointDeltaAxis2, value: dx)
        event.setDoubleValueField(.scrollWheelEventFixedPtDeltaAxis1, value: dy)
        event.setDoubleValueField(.scrollWheelEventFixedPtDeltaAxis2, value: dx)
        event.setIntegerValueField(.scrollWheelEventScrollPhase, value: scrollPhase)
        event.setIntegerValueField(.scrollWheelEventMomentumPhase, value: momentumPhase)
        event.post(tap: .cghidEventTap)
    }
}

// MARK: - Accessibility Text Focus Detector

final class TextFocusMonitor: @unchecked Sendable {
    private let editableRoles: Set<String> = [
        kAXTextFieldRole as String,
        kAXTextAreaRole as String,
        kAXComboBoxRole as String,
        "AXSearchField",
        "AXTextView"
    ]

    func isTextInputFocused() -> Bool {
        guard AXIsProcessTrusted() else { return false }
        let systemWide = AXUIElementCreateSystemWide()
        var focusedRef: CFTypeRef?
        let err = AXUIElementCopyAttributeValue(systemWide, kAXFocusedUIElementAttribute as CFString, &focusedRef)
        guard err == .success, let ref = focusedRef else { return false }
        let element = ref as! AXUIElement

        var roleRef: CFTypeRef?
        if AXUIElementCopyAttributeValue(element, kAXRoleAttribute as CFString, &roleRef) == .success,
           let role = roleRef as? String {
            if editableRoles.contains(role) {
                // Exclude read-only static text fields
                var settable: DarwinBoolean = false
                if AXUIElementIsAttributeSettable(element, kAXValueAttribute as CFString, &settable) == .success {
                    return settable.boolValue
                }
                return true
            }
            // Web browsers (Chrome / Safari / Electron) expose editable inputs inside AXWebArea or AXGroup
            if role == "AXWebArea" || role == kAXGroupRole as String {
                var subroleRef: CFTypeRef?
                if AXUIElementCopyAttributeValue(element, kAXSubroleAttribute as CFString, &subroleRef) == .success,
                   let subrole = subroleRef as? String,
                   subrole == "AXSearchField" || subrole == "AXTextField" {
                    return true
                }
                var editableRef: CFTypeRef?
                if AXUIElementCopyAttributeValue(element, "AXEditable" as CFString, &editableRef) == .success,
                   let editable = editableRef as? Bool, editable {
                    return true
                }
            }
        }
        return false
    }
}

// MARK: - Network Bridge (Outbound Bonjour Browser -> Phone + Local Listener Fallback)

final class LinkpadBridgeServer: @unchecked Sendable {
    static let port: UInt16 = 19847
    static let serviceType = "_linkpad._tcp"
    static let phoneServiceType = "_linkpadphone._tcp"

    private let queue = DispatchQueue(label: "com.btremote.linkpad.net", qos: .userInteractive)
    private let scroller: NativeTrackpadScroller
    private let focusMonitor = TextFocusMonitor()

    private var listener: NWListener?
    private var browser: NWBrowser?
    private var outboundEndpoints: [NWEndpoint: ObjectIdentifier] = [:]
    private var clients: [ObjectIdentifier: NWConnection] = [:]
    private var buffers: [ObjectIdentifier: Data] = [:]
    private var focusTimer: DispatchSourceTimer?
    private var lastFocusedState: Bool = false

    var autoKeyboardFocusEnabled: Bool = true
    var onClientCountChanged: (@Sendable (Int) -> Void)?
    var onCenterCursorRequested: (@Sendable () -> Void)?
    var onAbsoluteMoveRequested: (@Sendable (Double, Double) -> Void)?

    init(scroller: NativeTrackpadScroller) {
        self.scroller = scroller
    }

    func start() {
        queue.async { [weak self] in
            self?.startOnQueue()
        }
    }

    func stop() {
        queue.async { [weak self] in
            guard let self else { return }
            self.focusTimer?.cancel()
            self.focusTimer = nil
            self.browser?.cancel()
            self.browser = nil
            self.outboundEndpoints.removeAll()
            for conn in self.clients.values { conn.cancel() }
            self.clients.removeAll()
            self.buffers.removeAll()
            self.listener?.cancel()
            self.listener = nil
            self.scroller.stopAll()
        }
    }

    private func startOnQueue() {
        let tcpOpts = NWProtocolTCP.Options()
        tcpOpts.noDelay = true
        let params = NWParameters(tls: nil, tcp: tcpOpts)
        params.allowLocalEndpointReuse = true

        // 1. Local TCP listener (works over USB `adb reverse` and when macOS Firewall allows)
        if let nwPort = NWEndpoint.Port(rawValue: Self.port) {
            do {
                let l = try NWListener(using: params, on: nwPort)
                l.service = NWListener.Service(name: Host.current().localizedName ?? "Mac", type: Self.serviceType)
                l.newConnectionHandler = { [weak self] conn in
                    self?.attachConnection(conn, endpoint: nil)
                }
                l.stateUpdateHandler = { state in
                    if case .failed(let err) = state {
                        NSLog("LinkpadHelper listener failed: \(err)")
                    }
                }
                l.start(queue: queue)
                listener = l
            } catch {
                NSLog("LinkpadHelper failed to start listener: \(error)")
            }
        }

        // 2. Outbound Bonjour browser for Linkpad Android phones (_linkpadphone._tcp):
        // Outbound TCP from macOS is NEVER blocked by macOS Application Firewall!
        let browseDesc = NWBrowser.Descriptor.bonjour(type: Self.phoneServiceType, domain: nil)
        let b = NWBrowser(for: browseDesc, using: params)
        b.browseResultsChangedHandler = { [weak self] results, _ in
            guard let self else { return }
            for result in results {
                if self.outboundEndpoints[result.endpoint] == nil && self.clients.isEmpty {
                    let conn = NWConnection(to: result.endpoint, using: params)
                    self.attachConnection(conn, endpoint: result.endpoint)
                }
            }
        }
        b.start(queue: queue)
        browser = b

        startFocusMonitorTimer()
    }

    private func attachConnection(_ conn: NWConnection, endpoint: NWEndpoint?) {
        let id = ObjectIdentifier(conn)
        clients[id] = conn
        buffers[id] = Data()
        if let ep = endpoint {
            outboundEndpoints[ep] = id
        }

        conn.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            switch state {
            case .ready:
                self.notifyClientCount()
                let focused = self.autoKeyboardFocusEnabled && self.focusMonitor.isTextInputFocused()
                self.lastFocusedState = focused
                self.sendJSON("{\"t\":\"f\",\"e\":\(focused ? "true" : "false")}\n", to: conn)
            case .failed, .cancelled:
                self.removeClient(id, endpoint: endpoint)
            default:
                break
            }
        }
        conn.start(queue: queue)
        receiveLoop(conn: conn, id: id, endpoint: endpoint)
    }

    private func removeClient(_ id: ObjectIdentifier, endpoint: NWEndpoint?) {
        if let conn = clients.removeValue(forKey: id) {
            conn.cancel()
        }
        if let ep = endpoint, outboundEndpoints[ep] == id {
            outboundEndpoints.removeValue(forKey: ep)
        }
        buffers.removeValue(forKey: id)
        if clients.isEmpty {
            scroller.stopAll()
        }
        notifyClientCount()
    }

    private func receiveLoop(conn: NWConnection, id: ObjectIdentifier, endpoint: NWEndpoint?) {
        conn.receive(minimumIncompleteLength: 1, maximumLength: 4096) { [weak self] data, _, isComplete, error in
            guard let self else { return }
            if let data = data, !data.isEmpty {
                var buf = self.buffers[id] ?? Data()
                buf.append(data)
                while let nlIndex = buf.firstIndex(of: 0x0A) {
                    let line = buf.subdata(in: 0..<nlIndex)
                    buf.removeSubrange(0...nlIndex)
                    self.handleLine(line, from: conn)
                }
                self.buffers[id] = buf
            }
            if isComplete || error != nil {
                self.removeClient(id, endpoint: endpoint)
                return
            }
            self.receiveLoop(conn: conn, id: id, endpoint: endpoint)
        }
    }

    private func handleLine(_ line: Data, from conn: NWConnection) {
        guard !line.isEmpty,
              let packet = try? JSONDecoder().decode(IncomingPacket.self, from: line) else {
            return
        }
        switch packet.t {
        case "s":
            scroller.handleScroll(
                phase: packet.p ?? "c",
                dx: packet.dx ?? 0,
                dy: packet.dy ?? 0,
                vx: packet.vx ?? 0,
                vy: packet.vy ?? 0
            )
        case "p":
            sendJSON("{\"t\":\"pong\"}\n", to: conn)
        case "c":
            onCenterCursorRequested?()
        case "m":
            if let x = packet.x, let y = packet.y {
                onAbsoluteMoveRequested?(x, y)
            }
        default:
            break
        }
    }

    private func startFocusMonitorTimer() {
        focusTimer?.cancel()
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + .milliseconds(350), repeating: .milliseconds(350), leeway: .milliseconds(50))
        timer.setEventHandler { [weak self] in
            guard let self, !self.clients.isEmpty else { return }
            let focused = self.autoKeyboardFocusEnabled && self.focusMonitor.isTextInputFocused()
            if focused != self.lastFocusedState {
                self.lastFocusedState = focused
                let msg = "{\"t\":\"f\",\"e\":\(focused ? "true" : "false")}\n"
                for conn in self.clients.values {
                    self.sendJSON(msg, to: conn)
                }
            }
        }
        focusTimer = timer
        timer.resume()
    }

    private func sendJSON(_ text: String, to conn: NWConnection) {
        guard let data = text.data(using: .utf8) else { return }
        conn.send(content: data, completion: .idempotent)
    }

    private func notifyClientCount() {
        let count = clients.count
        onClientCountChanged?(count)
    }
}

// MARK: - Multi-Display Cursor Finder & TV Display Lock

private final class CursorBeaconView: NSView {
    override func draw(_ dirtyRect: NSRect) {
        NSColor.clear.setFill()
        dirtyRect.fill()

        let inset = bounds.insetBy(dx: 8, dy: 8)
        let outer = NSBezierPath(ovalIn: inset)
        NSColor.systemCyan.withAlphaComponent(0.24).setFill()
        outer.fill()
        NSColor.systemCyan.withAlphaComponent(0.95).setStroke()
        outer.lineWidth = 4.0
        outer.stroke()

        let centerRect = NSRect(x: bounds.midX - 7, y: bounds.midY - 7, width: 14, height: 14)
        let dot = NSBezierPath(ovalIn: centerRect)
        NSColor.white.setFill()
        dot.fill()
    }
}

@MainActor
final class CursorLocatorManager {
    private var beaconWindow: NSWindow?
    private var beaconHideTask: DispatchWorkItem?
    private var mouseMonitor: Any?
    private var isWarping = false
    private var cachedBounds: CGRect?
    private var cachedBoundsTime: CFAbsoluteTime = 0

    var lockCursorToLargestDisplay: Bool = false {
        didSet { updateMouseMonitor() }
    }

    func stop() {
        removeMouseMonitor()
        beaconHideTask?.cancel()
        beaconHideTask = nil
        beaconWindow?.orderOut(nil)
        beaconWindow = nil
    }

    /// Selects the largest connected display (TV / external monitor when attached; main display otherwise).
    private func preferredDisplay() -> (screen: NSScreen, cgBounds: CGRect)? {
        var best: (NSScreen, CGRect, CGFloat)?
        for screen in NSScreen.screens {
            guard let idNum = screen.deviceDescription[NSDeviceDescriptionKey("NSScreenNumber")] as? NSNumber else {
                continue
            }
            let displayID = CGDirectDisplayID(idNum.uint32Value)
            let bounds = CGDisplayBounds(displayID)
            let area = bounds.width * bounds.height
            if best == nil || area > best!.2 {
                best = (screen, bounds, area)
            }
        }
        if let chosen = best {
            return (chosen.0, chosen.1)
        }
        return nil
    }

    /// Warps the cursor to the center of the largest (TV / main) display and flashes a subtle finder ring.
    func centerCursorOnPreferredDisplay() {
        guard let target = preferredDisplay() else { return }
        cachedBounds = target.cgBounds
        cachedBoundsTime = CFAbsoluteTimeGetCurrent()
        let cgCenter = CGPoint(x: target.cgBounds.midX, y: target.cgBounds.midY)

        isWarping = true
        CGAssociateMouseAndMouseCursorPosition(boolean_t(1))
        CGWarpMouseCursorPosition(cgCenter)
        // Post a tiny synthetic mouse-moved event so apps/macOS immediately wake & reveal a hidden cursor
        if let moveEv = CGEvent(mouseEventSource: nil, mouseType: .mouseMoved, mouseCursorPosition: cgCenter, mouseButton: .left) {
            moveEv.post(tap: .cghidEventTap)
        }
        isWarping = false

        showBeacon(atAppKitCenter: NSPoint(x: target.screen.frame.midX, y: target.screen.frame.midY))
    }

    /// Moves the cursor to normalized [0..1] x [0..1] coordinates on the largest (TV / main) display.
    func moveCursorAbsolute(normalizedX: Double, normalizedY: Double) {
        let now = CFAbsoluteTimeGetCurrent()
        let bounds: CGRect
        if let cached = cachedBounds, (now - cachedBoundsTime) < 2.0 {
            bounds = cached
        } else if let target = preferredDisplay() {
            cachedBounds = target.cgBounds
            cachedBoundsTime = now
            bounds = target.cgBounds
        } else {
            return
        }

        let nx = min(max(normalizedX, 0.0), 1.0)
        let ny = min(max(normalizedY, 0.0), 1.0)
        let pt = CGPoint(
            x: bounds.minX + nx * max(0.0, bounds.width - 1.0),
            y: bounds.minY + ny * max(0.0, bounds.height - 1.0)
        )

        let leftDown = CGEventSource.buttonState(.combinedSessionState, button: .left)
        let rightDown = CGEventSource.buttonState(.combinedSessionState, button: .right)
        let mouseType: CGEventType
        let button: CGMouseButton
        if leftDown {
            mouseType = .leftMouseDragged
            button = .left
        } else if rightDown {
            mouseType = .rightMouseDragged
            button = .right
        } else {
            mouseType = .mouseMoved
            button = .left
        }

        isWarping = true
        if let ev = CGEvent(mouseEventSource: nil, mouseType: mouseType, mouseCursorPosition: pt, mouseButton: button) {
            ev.post(tap: .cghidEventTap)
        }
        isWarping = false
    }

    private func showBeacon(atAppKitCenter center: NSPoint) {
        beaconHideTask?.cancel()
        let size: CGFloat = 112
        let frame = NSRect(x: center.x - size / 2, y: center.y - size / 2, width: size, height: size)

        let window: NSWindow
        if let existing = beaconWindow {
            window = existing
            window.setFrame(frame, display: true)
        } else {
            let w = NSWindow(
                contentRect: frame,
                styleMask: .borderless,
                backing: .buffered,
                defer: false
            )
            w.isOpaque = false
            w.backgroundColor = .clear
            w.hasShadow = false
            w.ignoresMouseEvents = true
            w.level = .screenSaver
            w.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .ignoresCycle]
            w.contentView = CursorBeaconView(frame: NSRect(x: 0, y: 0, width: size, height: size))
            beaconWindow = w
            window = w
        }

        window.alphaValue = 1.0
        window.orderFrontRegardless()

        NSAnimationContext.runAnimationGroup { ctx in
            ctx.duration = 0.65
            window.animator().alphaValue = 0.0
        }

        let hideWork = DispatchWorkItem { [weak self] in
            self?.beaconWindow?.orderOut(nil)
        }
        beaconHideTask = hideWork
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.68, execute: hideWork)
    }

    private func updateMouseMonitor() {
        if lockCursorToLargestDisplay {
            installMouseMonitor()
            clampCursorToLargestDisplayIfNeeded()
        } else {
            removeMouseMonitor()
        }
    }

    private func installMouseMonitor() {
        guard mouseMonitor == nil else { return }
        mouseMonitor = NSEvent.addGlobalMonitorForEvents(
            matching: [.mouseMoved, .leftMouseDragged, .rightMouseDragged]
        ) { [weak self] _ in
            Task { @MainActor in
                self?.clampCursorToLargestDisplayIfNeeded()
            }
        }
    }

    private func removeMouseMonitor() {
        if let mon = mouseMonitor {
            NSEvent.removeMonitor(mon)
            mouseMonitor = nil
        }
    }

    private func clampCursorToLargestDisplayIfNeeded() {
        guard lockCursorToLargestDisplay, !isWarping, NSScreen.screens.count > 1 else { return }
        guard let target = preferredDisplay(), let loc = CGEvent(source: nil)?.location else { return }

        let b = target.cgBounds
        let margin: CGFloat = 2.0
        let minX = b.minX + margin
        let maxX = b.maxX - margin
        let minY = b.minY + margin
        let maxY = b.maxY - margin

        if loc.x < minX || loc.x > maxX || loc.y < minY || loc.y > maxY {
            let clamped = CGPoint(
                x: min(max(loc.x, minX), maxX),
                y: min(max(loc.y, minY), maxY)
            )
            isWarping = true
            CGWarpMouseCursorPosition(clamped)
            isWarping = false
        }
    }
}

// MARK: - LaunchAgent Helper (Start at Login)

enum LaunchAgentManager {
    static let label = "com.btremote.linkpad.helper"

    static var plistURL: URL {
        FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Library/LaunchAgents/\(label).plist")
    }

    static var isEnabled: Bool {
        FileManager.default.fileExists(atPath: plistURL.path)
    }

    static func setEnabled(_ enable: Bool) {
        let fm = FileManager.default
        if !enable {
            try? fm.removeItem(at: plistURL)
            return
        }
        let dir = plistURL.deletingLastPathComponent()
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)

        let appPath = Bundle.main.bundlePath
        let executablePath = Bundle.main.executablePath ?? "\(appPath)/Contents/MacOS/LinkpadHelper"
        let plist: [String: Any] = [
            "Label": label,
            "ProgramArguments": [executablePath],
            "RunAtLoad": true,
            "KeepAlive": false
        ]
        if let data = try? PropertyListSerialization.data(fromPropertyList: plist, format: .xml, options: 0) {
            try? data.write(to: plistURL, options: .atomic)
        }
    }
}

// MARK: - Menu Bar App Delegate

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    private var statusItem: NSStatusItem!
    private let scroller = NativeTrackpadScroller()
    private let cursorLocator = CursorLocatorManager()
    private lazy var server = LinkpadBridgeServer(scroller: scroller)

    private var statusMenuItem: NSMenuItem!
    private var axMenuItem: NSMenuItem!
    private var autoKbItem: NSMenuItem!
    private var invertItem: NSMenuItem!
    private var lockDisplayItem: NSMenuItem!
    private var loginItem: NSMenuItem!
    private var axPollTimer: Timer?
    private var connectedCount = 0

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)

        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        updateStatusIcon()

        let menu = NSMenu()
        statusMenuItem = NSMenuItem(title: "Starting Linkpad Helper…", action: nil, keyEquivalent: "")
        statusMenuItem.isEnabled = false
        menu.addItem(statusMenuItem)

        axMenuItem = NSMenuItem(title: "Step 1: Grant Accessibility Access…", action: #selector(requestAccessibility), keyEquivalent: "")
        axMenuItem.target = self
        menu.addItem(axMenuItem)

        let centerItem = NSMenuItem(title: "Center Cursor on TV / Largest Display", action: #selector(centerCursorNow), keyEquivalent: "")
        centerItem.target = self
        menu.addItem(centerItem)

        let guideItem = NSMenuItem(title: "Setup & Troubleshooting Guide…", action: #selector(showSetupGuide), keyEquivalent: "")
        guideItem.target = self
        menu.addItem(guideItem)

        let revealItem = NSMenuItem(title: "Reveal LinkpadHelper.app in Finder", action: #selector(revealInFinder), keyEquivalent: "")
        revealItem.target = self
        menu.addItem(revealItem)

        menu.addItem(.separator())

        autoKbItem = NSMenuItem(title: "Auto-Open Phone Keyboard on Text Focus", action: #selector(toggleAutoKb), keyEquivalent: "")
        autoKbItem.target = self
        autoKbItem.state = .on
        menu.addItem(autoKbItem)

        lockDisplayItem = NSMenuItem(title: "Keep Cursor on TV / Largest Display", action: #selector(toggleLockDisplay), keyEquivalent: "")
        lockDisplayItem.target = self
        lockDisplayItem.state = .off
        menu.addItem(lockDisplayItem)

        invertItem = NSMenuItem(title: "Invert Scroll Direction", action: #selector(toggleInvert), keyEquivalent: "")
        invertItem.target = self
        invertItem.state = .off
        menu.addItem(invertItem)

        loginItem = NSMenuItem(title: "Launch at Login", action: #selector(toggleLoginItem), keyEquivalent: "")
        loginItem.target = self
        loginItem.state = LaunchAgentManager.isEnabled ? .on : .off
        menu.addItem(loginItem)

        menu.addItem(.separator())

        let quitItem = NSMenuItem(title: "Quit Linkpad Helper", action: #selector(quitApp), keyEquivalent: "q")
        quitItem.target = self
        menu.addItem(quitItem)

        statusItem.menu = menu

        server.onClientCountChanged = { [weak self] count in
            DispatchQueue.main.async {
                self?.connectedCount = count
                self?.updateStatusUI()
            }
        }
        server.onCenterCursorRequested = { [weak self] in
            DispatchQueue.main.async {
                self?.cursorLocator.centerCursorOnPreferredDisplay()
            }
        }
        server.onAbsoluteMoveRequested = { [weak self] x, y in
            DispatchQueue.main.async {
                self?.cursorLocator.moveCursorAbsolute(normalizedX: x, normalizedY: y)
            }
        }
        server.start()

        updateStatusUI()
        // Prompt once if Accessibility not granted yet
        if !AXIsProcessTrusted() {
            promptAccessibilityOnce()
        }
        axPollTimer = Timer.scheduledTimer(withTimeInterval: 2.0, repeats: true) { [weak self] _ in
            Task { @MainActor in
                self?.updateStatusUI()
            }
        }
    }

    func applicationWillTerminate(_ notification: Notification) {
        axPollTimer?.invalidate()
        cursorLocator.stop()
        server.stop()
    }

    private func updateStatusIcon() {
        guard let button = statusItem.button else { return }
        let trusted = AXIsProcessTrusted()
        let symbol: String
        let tooltip: String
        if !trusted {
            symbol = "exclamationmark.triangle"
            tooltip = "Linkpad Helper — Accessibility permission required"
        } else if connectedCount > 0 {
            symbol = "hand.point.up.left.fill"
            tooltip = "Linkpad Helper — Connected (\(connectedCount) phone)"
        } else {
            symbol = "hand.point.up.left"
            tooltip = "Linkpad Helper — Waiting for phone on Wi-Fi or USB"
        }
        button.toolTip = tooltip
        if let img = NSImage(systemSymbolName: symbol, accessibilityDescription: "Linkpad Helper") {
            img.isTemplate = true
            button.image = img
        } else {
            button.title = !trusted ? "LP!" : (connectedCount > 0 ? "LP●" : "LP")
        }
    }

    private func updateStatusUI() {
        updateStatusIcon()
        let trusted = AXIsProcessTrusted()
        if !trusted {
            statusMenuItem.title = "⚠ Setup needed · Accessibility not granted yet"
        } else if connectedCount > 0 {
            statusMenuItem.title = "● Connected (\(connectedCount) phone) · Native 120Hz Scroll"
        } else {
            statusMenuItem.title = "○ Waiting for phone on Wi-Fi / USB (port \(LinkpadBridgeServer.port))"
        }
        if trusted {
            axMenuItem.title = "Accessibility: Granted ✓"
            axMenuItem.isEnabled = false
        } else {
            axMenuItem.title = "⚠ Step 1: Grant Accessibility Access…"
            axMenuItem.isEnabled = true
        }
        loginItem.state = LaunchAgentManager.isEnabled ? .on : .off
    }

    private func promptAccessibilityOnce() {
        let key = "AXTrustedCheckOptionPrompt"
        let opts = [key: true] as CFDictionary
        _ = AXIsProcessTrustedWithOptions(opts)
    }

    @objc private func requestAccessibility() {
        promptAccessibilityOnce()
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
            NSWorkspace.shared.open(url)
        }
    }

    @objc private func revealInFinder() {
        NSWorkspace.shared.activateFileViewerSelecting([Bundle.main.bundleURL])
    }

    @objc private func showSetupGuide() {
        NSApp.activate(ignoringOtherApps: true)
        let trusted = AXIsProcessTrusted()
        let alert = NSAlert()
        alert.alertStyle = .informational
        alert.messageText = "Linkpad Helper Setup"
        alert.informativeText = """
        Status: Accessibility \(trusted ? "Granted ✓" : "Required ⚠") · Phones connected: \(connectedCount)

        1. Bluetooth (Android Linkpad):
           Open Linkpad → Connect tab → Scan and pair with this Mac (pointer, clicks & keyboard work standalone over Bluetooth).

        2. Accessibility (macOS — required for 120Hz scroll & Auto-Keyboard):
           (First launch from a shared zip: if macOS blocks opening, click "Open Anyway" in System Settings → Privacy & Security.)
           Then open System Settings → Privacy & Security → Accessibility and enable:
           \(Bundle.main.bundlePath)
           (Tip: If you updated an ad-hoc copy and toggling doesn't stick, remove the old entry with '-' and add it again with '+'.)

        3. Local Network (Wi-Fi or USB):
           Keep Mac and phone on the same Wi-Fi network (LinkpadHelper connects outbound via Bonjour, bypassing macOS Firewall).
           On GrapheneOS / privacy Android ROMs, make sure the Network permission is enabled in Linkpad's App Info.
        """
        alert.addButton(withTitle: "OK")
        alert.addButton(withTitle: "Open Accessibility Settings")
        alert.addButton(withTitle: "Reveal App in Finder")

        let response = alert.runModal()
        if response == .alertSecondButtonReturn {
            requestAccessibility()
        } else if response == .alertThirdButtonReturn {
            revealInFinder()
        }
    }

    @objc private func centerCursorNow() {
        cursorLocator.centerCursorOnPreferredDisplay()
    }

    @objc private func toggleLockDisplay() {
        let next = lockDisplayItem.state != .on
        lockDisplayItem.state = next ? .on : .off
        cursorLocator.lockCursorToLargestDisplay = next
    }

    @objc private func toggleAutoKb() {
        let next = autoKbItem.state != .on
        autoKbItem.state = next ? .on : .off
        server.autoKeyboardFocusEnabled = next
    }

    @objc private func toggleInvert() {
        let next = invertItem.state != .on
        invertItem.state = next ? .on : .off
        scroller.invertDirection = next
    }

    @objc private func toggleLoginItem() {
        let next = loginItem.state != .on
        LaunchAgentManager.setEnabled(next)
        loginItem.state = LaunchAgentManager.isEnabled ? .on : .off
    }

    @objc private func quitApp() {
        NSApp.terminate(nil)
    }
}

@main
struct LinkpadHelperMain {
    @MainActor
    static func main() {
        let app = NSApplication.shared
        let delegate = AppDelegate()
        app.delegate = delegate
        app.run()
    }
}
