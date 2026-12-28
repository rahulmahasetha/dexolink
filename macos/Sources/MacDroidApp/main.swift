import AppKit
import SwiftUI
import Network
import UserNotifications
import Core
import Networking
import Crypto
import CryptoKit
import UI

// Use NSApplication directly instead of SwiftUI @main App,
// because `swift run` does not create a proper .app bundle
// and SwiftUI MenuBarExtra silently fails without one.

let app = NSApplication.shared
app.setActivationPolicy(.accessory) // Menu-bar-only app, no Dock icon

// NSApplication.delegate is weak — we must keep a strong global reference
// to prevent the delegate from being deallocated.
let appDelegate = MacDroidAppDelegate()
app.delegate = appDelegate
app.run()


class MacDroidAppDelegate: NSObject, NSApplicationDelegate, UNUserNotificationCenterDelegate, NSPopoverDelegate {
    private var statusItem: NSStatusItem!
    private let statusDropTarget = StatusItemDropTarget()
    private var popover: NSPopover!
    private var globalEventMonitor: Any?
    private var localEventMonitor: Any?
    let appState = AppState()

    func applicationDidFinishLaunching(_ notification: Notification) {
        // Configure native system notifications for device pairing and continuity
        let center = UNUserNotificationCenter.current()
        center.delegate = self

        let acceptAction = UNNotificationAction(identifier: "ACCEPT_PAIRING", title: "Accept", options: [.foreground])
        let rejectAction = UNNotificationAction(identifier: "REJECT_PAIRING", title: "Reject", options: [.destructive])
        let category = UNNotificationCategory(identifier: "PAIRING_CATEGORY", actions: [acceptAction, rejectAction], intentIdentifiers: [], options: [])

        let continueAction = UNNotificationAction(identifier: "CONTINUE_ACTION", title: "Continue on Mac", options: [.foreground])
        let dismissAction = UNNotificationAction(identifier: "DISMISS_ACTION", title: "Dismiss", options: [.destructive])
        let continuityCategory = UNNotificationCategory(identifier: "CONTINUITY_CATEGORY", actions: [continueAction, dismissAction], intentIdentifiers: [], options: [])

        center.setNotificationCategories([category, continuityCategory])

        center.requestAuthorization(options: [.alert, .sound, .badge]) { granted, error in
            if granted {
                print("macOS system notification authorization granted")
            } else if let error = error {
                print("Notification auth error: \(error.localizedDescription)")
            }
        }

        // Create the status bar item
        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)

        if let button = statusItem.button {
            updateStatusBarIcon()
            button.action = #selector(handleStatusBarClick(_:))
            button.target = self
            button.sendAction(on: [.leftMouseUp, .rightMouseUp])
            statusDropTarget.onEnter = { [weak self] in
                guard let self = self, !self.popover.isShown else { return }
                self.togglePopover()
            }
            statusDropTarget.onDrop = { [weak self] urls in self?.appState.sendFiles(urls) }
            button.window?.registerForDraggedTypes([.fileURL])
            button.window?.delegate = statusDropTarget
        }

        appState.onMasterStateChanged = { [weak self] _ in
            DispatchQueue.main.async {
                self?.updateStatusBarIcon()
            }
        }

        // Create the popover that shows our SwiftUI view
        popover = NSPopover()
        popover.contentSize = NSSize(width: 580, height: 580)
        popover.behavior = .transient
        popover.delegate = self
        popover.appearance = appState.appearanceMode.nsAppearance
        popover.contentViewController = NSHostingController(
            rootView: MenuBarView(appState: appState)
        )

        appState.onAppearanceChanged = { [weak self] mode in
            DispatchQueue.main.async {
                self?.popover?.appearance = mode.nsAppearance
            }
        }

        print("MacDroid is running in the menu bar!")
        print("   Click the antenna icon in your menu bar to open.")

        // Register native system Services provider so DexoLink appears in macOS Services & Share menus
        NSApplication.shared.servicesProvider = self
        NSUpdateDynamicServices()

        // Handle direct file launches via CLI or Finder open
        let launchArgs = Array(CommandLine.arguments.dropFirst())
        let fileArgs = launchArgs.filter { FileManager.default.fileExists(atPath: $0) }.map { URL(fileURLWithPath: $0) }
        if !fileArgs.isEmpty {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { [weak self] in
                guard let self = self else { return }
                ShareWindowController.present(appState: self.appState, urls: fileArgs, text: nil)
            }
        }

        // Automatically open the popover on launch so the user sees the interface immediately
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { [weak self] in
            guard let self = self, let button = self.statusItem.button else { return }
            self.popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
            self.popover.contentViewController?.view.window?.makeKey()
        }
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification, withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([.banner, .sound])
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse, withCompletionHandler completionHandler: @escaping () -> Void) {
        if response.actionIdentifier == "ACCEPT_PAIRING" {
            DispatchQueue.main.async {
                self.appState.acceptIncomingPairing()
            }
        } else if response.actionIdentifier == "REJECT_PAIRING" {
            DispatchQueue.main.async {
                self.appState.rejectIncomingPairing()
            }
        } else if response.actionIdentifier == "CONTINUE_ACTION" {
            DispatchQueue.main.async {
                _ = self.appState.continuityManager.continueIncomingActivity()
            }
        } else if response.actionIdentifier == "DISMISS_ACTION" {
            DispatchQueue.main.async {
                self.appState.continuityManager.dismissIncomingActivity()
            }
        } else if let filePath = response.notification.request.content.userInfo["filePath"] as? String {
            DispatchQueue.main.async {
                let url = URL(fileURLWithPath: filePath)
                if FileManager.default.fileExists(atPath: filePath) {
                    NSWorkspace.shared.activateFileViewerSelecting([url])
                } else {
                    NSWorkspace.shared.open(self.appState.transferManager.downloadDirectory)
                }
            }
        } else {
            DispatchQueue.main.async {
                if let button = self.statusItem.button, !self.popover.isShown {
                    self.popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
                }
            }
        }
        completionHandler()
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        return false // Keep running as a menu bar app even with no windows
    }

    func updateStatusBarIcon() {
        guard let button = statusItem?.button else { return }
        let symbolName = appState.isEnabled ? "antenna.radiowaves.left.and.right" : "antenna.radiowaves.left.and.right.slash"
        let description = appState.isEnabled ? "DexoLink: On" : "DexoLink: Off"
        button.image = NSImage(systemSymbolName: symbolName, accessibilityDescription: description)
    }

    @objc func handleStatusBarClick(_ sender: NSStatusBarButton) {
        guard let event = NSApp.currentEvent else {
            togglePopover()
            return
        }

        if event.type == .rightMouseUp || event.modifierFlags.contains(.control) {
            showContextMenu(at: sender)
        } else {
            togglePopover()
        }
    }

    private func showContextMenu(at button: NSStatusBarButton) {
        if popover.isShown {
            popover.performClose(nil)
        }

        let menu = NSMenu()

        // Header Title
        let headerItem = NSMenuItem(title: "DexoLink", action: nil, keyEquivalent: "")
        headerItem.isEnabled = false
        menu.addItem(headerItem)

        // Toggle Switch Item
        let isEnabled = appState.isEnabled
        let toggleTitle = isEnabled ? "Turn DexoLink Off" : "Turn DexoLink On"
        let toggleItem = NSMenuItem(title: toggleTitle, action: #selector(toggleMasterFromMenu), keyEquivalent: "")
        toggleItem.target = self
        toggleItem.image = NSImage(systemSymbolName: isEnabled ? "antenna.radiowaves.left.and.right.slash" : "antenna.radiowaves.left.and.right", accessibilityDescription: nil)
        menu.addItem(toggleItem)

        menu.addItem(NSMenuItem.separator())

        // Quick Status Info
        let statusText: String
        if !isEnabled {
            statusText = "Status: Off (0% Battery & CPU)"
        } else if appState.connectionState.isConnected {
            statusText = "Connected to \(appState.connectedDeviceName ?? "Device")"
        } else if let paired = TrustStore.shared.getPairedDevice() {
            statusText = "Paired with \(paired.deviceName) (Searching...)"
        } else {
            statusText = "Active • Ready to pair"
        }
        let statusMenuItem = NSMenuItem(title: statusText, action: nil, keyEquivalent: "")
        statusMenuItem.isEnabled = false
        menu.addItem(statusMenuItem)

        menu.addItem(NSMenuItem.separator())

        // Open Popover
        let openItem = NSMenuItem(title: "Open DexoLink...", action: #selector(openPopoverFromMenu), keyEquivalent: "o")
        openItem.target = self
        menu.addItem(openItem)

        // Quit
        let quitItem = NSMenuItem(title: "Quit DexoLink", action: #selector(quitApp), keyEquivalent: "q")
        quitItem.target = self
        menu.addItem(quitItem)

        menu.popUp(positioning: nil, at: NSPoint(x: 0, y: button.bounds.height + 4), in: button)
    }

    @objc func toggleMasterFromMenu() {
        appState.toggleMasterSwitch()
    }

    @objc func openPopoverFromMenu() {
        if !popover.isShown, let button = statusItem.button {
            popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
            popover.contentViewController?.view.window?.makeKey()
            startDismissalMonitors()
        }
    }

    @objc func quitApp() {
        NSApplication.shared.terminate(nil)
    }

    @objc func togglePopover() {
        guard let button = statusItem.button else { return }

        if popover.isShown {
            popover.close()
            stopDismissalMonitors()
        } else {
            popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
            // Bring popover window to front
            popover.contentViewController?.view.window?.makeKey()
            startDismissalMonitors()
        }
    }

    // MARK: - NSPopoverDelegate & Outside Click Dismissal
    func popoverShouldClose(_ popover: NSPopover) -> Bool {
        return true
    }

    func popoverWillShow(_ notification: Notification) {
        startDismissalMonitors()
    }

    func popoverDidClose(_ notification: Notification) {
        stopDismissalMonitors()
    }

    private func startDismissalMonitors() {
        stopDismissalMonitors()

        // 1. Global monitor: Intercepts clicks on external apps, the desktop, or other menu bar items (Wi-Fi, Bluetooth)
        globalEventMonitor = NSEvent.addGlobalMonitorForEvents(matching: [.leftMouseDown, .rightMouseDown, .otherMouseDown]) { [weak self] _ in
            guard let self = self, self.popover.isShown else { return }
            DispatchQueue.main.async {
                if self.popover.isShown {
                    self.popover.close()
                }
            }
        }

        // 2. Local monitor: Intercepts clicks within our own process (e.g. outside popover window but on other elements)
        localEventMonitor = NSEvent.addLocalMonitorForEvents(matching: [.leftMouseDown, .rightMouseDown, .otherMouseDown]) { [weak self] event in
            guard let self = self, self.popover.isShown else { return event }

            // Allow interaction inside the popover window or any sheet window attached to it
            let popoverWindow = self.popover.contentViewController?.view.window
            if let pw = popoverWindow {
                if event.window == pw || event.window?.sheetParent == pw {
                    return event
                }
            }

            // Allow toggle clicks directly on the status bar icon button
            if let buttonWindow = self.statusItem.button?.window, event.window == buttonWindow {
                let pointInButton = self.statusItem.button?.convert(event.locationInWindow, from: nil) ?? .zero
                if self.statusItem.button?.bounds.contains(pointInButton) == true {
                    return event
                }
            }

            DispatchQueue.main.async {
                if self.popover.isShown {
                    self.popover.close()
                }
            }
            return event
        }
    }

    private func stopDismissalMonitors() {
        if let monitor = globalEventMonitor {
            NSEvent.removeMonitor(monitor)
            globalEventMonitor = nil
        }
        if let monitor = localEventMonitor {
            NSEvent.removeMonitor(monitor)
            localEventMonitor = nil
        }
    }

    // MARK: - Native macOS Services Provider & System Share Target
    @objc func shareToDexoLink(_ pboard: NSPasteboard, userData: String, error: AutoreleasingUnsafeMutablePointer<NSString?>) {
        var urls: [URL] = []
        var text: String? = nil

        // 1. Try reading file URLs
        if let fileURLs = pboard.readObjects(forClasses: [NSURL.self], options: nil) as? [URL], !fileURLs.isEmpty {
            urls = fileURLs
        } else if let filenames = pboard.propertyList(forType: .init("NSFilenamesPboardType")) as? [String] {
            urls = filenames.map { URL(fileURLWithPath: $0) }
        }

        // 2. Try reading string or public URL if no files
        if urls.isEmpty {
            if let string = pboard.string(forType: .string) {
                text = string
            } else if let urlString = pboard.string(forType: .init("public.url")) {
                text = urlString
            }
        }

        guard !urls.isEmpty || (text != nil && !text!.isEmpty) else {
            error.pointee = "No compatible files or text found to share via DexoLink." as NSString
            return
        }

        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            if !self.appState.isEnabled {
                self.appState.setMasterEnabled(true)
            }
            ShareWindowController.present(appState: self.appState, urls: urls, text: text)
        }
    }

    // MARK: - Finder "Open With" / File Handlers
    func application(_ sender: NSApplication, openFiles filenames: [String]) {
        let urls = filenames.map { URL(fileURLWithPath: $0) }
        guard !urls.isEmpty else { return }
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            if !self.appState.isEnabled {
                self.appState.setMasterEnabled(true)
            }
            ShareWindowController.present(appState: self.appState, urls: urls, text: nil)
        }
        sender.reply(toOpenOrPrint: .success)
    }

    // MARK: - Custom URL Scheme & Universal Open (dexolink://share?text=... or dexolink://share?file=...)
    func application(_ application: NSApplication, open urls: [URL]) {
        var fileUrls: [URL] = []
        var shareText: String? = nil

        for url in urls {
            if url.scheme?.lowercased() == "dexolink" {
                if let components = URLComponents(url: url, resolvingAgainstBaseURL: false) {
                    if let textItem = components.queryItems?.first(where: { $0.name == "text" || $0.name == "url" })?.value {
                        shareText = textItem
                    }
                    if let fileItem = components.queryItems?.first(where: { $0.name == "file" || $0.name == "path" })?.value {
                        fileUrls.append(URL(fileURLWithPath: fileItem))
                    }
                }
            } else if url.isFileURL {
                fileUrls.append(url)
            }
        }

        if !fileUrls.isEmpty || shareText != nil {
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                if !self.appState.isEnabled {
                    self.appState.setMasterEnabled(true)
                }
                ShareWindowController.present(appState: self.appState, urls: fileUrls, text: shareText)
            }
        }
    }
}

public enum AppAppearanceMode: String, CaseIterable, Identifiable {
    case system = "System"
    case light = "Light"
    case dark = "Dark"

    public var id: String { rawValue }

    public var colorScheme: ColorScheme? {
        switch self {
        case .system: return nil
        case .light: return .light
        case .dark: return .dark
        }
    }

    public var nsAppearance: NSAppearance? {
        switch self {
        case .system: return nil
        case .light: return NSAppearance(named: .aqua)
        case .dark: return NSAppearance(named: .darkAqua)
        }
    }
}

public struct PairingRequestInfo: Equatable {
    public let peerName: String
    public let publicKey: String
    public let pin: String
    public var peerSessionId: String = ""
}

public enum VirtualCameraState: Equatable {
    case installed
    case notInstalled
    case installing
    case needsApproval
    case failed(String)
}

// A state object to hold our managers and pass them to the UI
class AppState: ObservableObject {
    let connectionManager = ConnectionManager()
    let discoveryService = DiscoveryService()
    let transferManager: TransferManager
    let clipboardManager = ClipboardManager()
    let pairingManager = PairingManager()
    let continuityManager = ContinuityManager.shared
    let streamManager = StreamManager.shared
    let updateManager = MacUpdateManager.shared

    var onAppearanceChanged: ((AppAppearanceMode) -> Void)?

    @Published var appearanceMode: AppAppearanceMode = .system {
        didSet {
            UserDefaults.standard.set(appearanceMode.rawValue, forKey: "dexolink_appearance_mode")
            onAppearanceChanged?(appearanceMode)
        }
    }

    var isDarkTheme: Bool {
        switch appearanceMode {
        case .system:
            return NSApp.effectiveAppearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua
        case .light:
            return false
        case .dark:
            return true
        }
    }

    @Published var isEnabled: Bool
    @Published var isDiscovering = false
    @Published var isActivelyScanning = false
    @Published var discoveryEnabled = true
    @Published var discoveredDevices: [DiscoveredDevice] = []
    @Published var connectionState: ConnectionState = .disconnected
    @Published var connectedDeviceName: String? = nil
    @Published var connectedDeviceId: String? = nil
    @Published var connectedDeviceType: String? = nil
    @Published var pairingPin: String? = nil
    @Published var incomingPairingRequest: PairingRequestInfo? = nil
    @Published var lastPingLatencyMs: Int? = nil
    @Published var statusMessage: String = "Ready to connect"
    @Published var localIP: String = "Detecting..."
    @Published var lastSyncedClipboardSnippet: String? = nil
    @Published var activeTransfer: TransferItem? = nil
    @Published var recentTransfers: [TransferItem] = []
    @Published var clipboardHistory: [ClipboardHistoryItem] = []
    @Published var isClipboardSyncEnabled: Bool = true
    @Published var isEnhancedClipboardEnabled: Bool = false
    @Published var isAutoPasteAtCursorEnabled: Bool = false
    @Published var isClipboardNotificationEnabled: Bool = true
    @Published var isDeviceNotificationsEnabled: Bool = true
    @Published var macNotificationsBlocked = false

    func refreshNotificationPermission() {
        UNUserNotificationCenter.current().getNotificationSettings { settings in
            let blocked = settings.authorizationStatus == .denied || settings.alertSetting == .disabled
            DispatchQueue.main.async { self.macNotificationsBlocked = blocked }
        }
    }

    func openNotificationSettings() {
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { _, _ in
            self.refreshNotificationPermission()
        }
        if let url = URL(string: "x-apple.systempreferences:com.apple.Notifications-Settings.extension?id=com.dexolink.macos") {
            NSWorkspace.shared.open(url)
        }
    }
    @Published var isMultiplePairedDevicesEnabled: Bool = false
    @Published var isCameraSharingEnabled: Bool = false
    @Published var isScreenSharingEnabled: Bool = false
    @Published var isDesktopModeEnabled: Bool = false
    @Published var selectedTargetDeviceId: String? = nil
    @Published var userExplicitlyDisconnected: Bool = false
    @Published var connectedPeers: [PeerInfo] = []
    @Published var virtualCameraState: VirtualCameraState = .notInstalled
    @Published var isAutoTypeIncomingEnabled: Bool = false
    @Published var tlsFingerprint: String = ""
    /// Phones that were disconnected on purpose; we won't auto-dial them until someone reconnects.
    var heldDeviceIds: Set<String> = []
    private var postedNotices: Set<String> = []
    var onMasterStateChanged: ((Bool) -> Void)?

    var activeFeaturesCount: Int {
        var count = 0
        if continuityManager.isEnabled { count += 1 }
        if isClipboardSyncEnabled { count += 1 }
        if isEnhancedClipboardEnabled { count += 1 }
        if isDeviceNotificationsEnabled { count += 1 }
        if isMultiplePairedDevicesEnabled { count += 1 }
        if isCameraSharingEnabled { count += 1 }
        if isScreenSharingEnabled { count += 1 }
        if isDesktopModeEnabled { count += 1 }
        return count
    }

    private var pingStartTime: Date?
    private var activeScanTimer: Timer?
    private var backgroundAvailabilityTimer: Timer?

    init() {
        let savedState = UserDefaults.standard.object(forKey: "dexolink_master_enabled") as? Bool ?? true
        self.isEnabled = savedState

        self.transferManager = TransferManager(connectionManager: connectionManager)
        self.localIP = AppState.getLocalIP() ?? "Unavailable"
        self.recentTransfers = self.transferManager.completedTransfers
        self.clipboardHistory = self.clipboardManager.history
        self.isClipboardSyncEnabled = UserDefaults.standard.object(forKey: "dexolink_clipboard_sync_enabled") as? Bool ?? true
        self.isEnhancedClipboardEnabled = self.clipboardManager.isEnhancedClipboardEnabled
        self.isAutoPasteAtCursorEnabled = UserDefaults.standard.bool(forKey: "dexolink_auto_paste_at_cursor_enabled")
        self.isClipboardNotificationEnabled = UserDefaults.standard.object(forKey: "dexolink_clipboard_notification_enabled") as? Bool ?? true
        self.isDeviceNotificationsEnabled = UserDefaults.standard.object(forKey: "dexolink_device_notifications_enabled") as? Bool ?? true
        self.isMultiplePairedDevicesEnabled = UserDefaults.standard.bool(forKey: "dexolink_multiple_paired_devices_enabled")
        self.isCameraSharingEnabled = UserDefaults.standard.bool(forKey: "dexolink_camera_sharing_enabled")
        self.isScreenSharingEnabled = UserDefaults.standard.bool(forKey: "dexolink_screen_sharing_enabled")
        self.isDesktopModeEnabled = UserDefaults.standard.bool(forKey: "dexolink_desktop_mode_enabled")
        self.isAutoTypeIncomingEnabled = UserDefaults.standard.bool(forKey: "dexolink_auto_type_incoming_enabled")
        TrustStore.shared.isMultiplePairedDevicesEnabled = self.isMultiplePairedDevicesEnabled
        if let savedAppearance = UserDefaults.standard.string(forKey: "dexolink_appearance_mode"),
           let mode = AppAppearanceMode(rawValue: savedAppearance) {
            self.appearanceMode = mode
        }

        // Wire up delegates
        discoveryService.delegate = self
        connectionManager.delegate = self
        clipboardManager.setConnectionManager(connectionManager)
        clipboardManager.delegate = self
        continuityManager.setConnectionManager(connectionManager)
        streamManager.setConnectionManager(connectionManager)
        connectionManager.localDeviceId = CryptoService.shared.deviceId
        streamManager.isCameraSharingEnabled = self.isCameraSharingEnabled
        streamManager.isScreenSharingEnabled = self.isScreenSharingEnabled
        streamManager.isDesktopModeEnabled = self.isDesktopModeEnabled
        transferManager.delegate = self

        streamManager.onRemoteCameraFrameReceived = { streamId, image, width, height in
            CameraStreamWindowController.shared.updateFrame(image, width: width, height: height)
            VirtualCameraWriter.shared.writeFrame(image: image, width: width, height: height)
        }
        streamManager.onRemoteScreenFrameReceived = { streamId, image, width, height in
            ScreenStreamWindowController.shared.updateFrame(image, width: width, height: height)
        }
        streamManager.onRemoteH264FrameReceived = { streamId, data, keyframe, width, height in
            ScreenStreamWindowController.shared.updateH264Frame(data, keyframe: keyframe, width: width, height: height)
        }
        streamManager.onRemoteStreamStarted = { [weak self] streamId, streamType in
            let devName = self?.connectionManager.peerForStream(streamId)?.deviceName ?? self?.connectedDeviceName ?? "Connected Device"
            if streamType == "camera" {
                CameraStreamWindowController.shared.showStream(streamId: streamId, deviceName: devName)
            } else if streamType == "screen" || streamType == "desktop_mode" {
                ScreenStreamWindowController.shared.showStream(streamId: streamId, deviceName: devName)
            }
        }
        CameraExtensionManager.shared.onStatusChanged = { [weak self] status in
            self?.applyCameraExtensionStatus(status)
        }
        applyCameraExtensionStatus(CameraExtensionManager.shared.status)
        tlsFingerprint = TlsIdentity.shared.localFingerprint
        if let err = TlsIdentity.shared.errorDescription {
            statusMessage = "TLS identity unavailable: \(err)"
        }
        HotKeyManager.shared.register(keyCode: 9, modifiers: KeystrokeTyper.modCommand | KeystrokeTyper.modOption | KeystrokeTyper.modControl) {
            _ = KeystrokeTyper.typeClipboardAtCursor()
        }
        HotKeyManager.shared.register(keyCode: 31, modifiers: KeystrokeTyper.modCommand | KeystrokeTyper.modOption | KeystrokeTyper.modControl) { [weak self] in
            self?.captureScreenText()
        }
        streamManager.onRemoteStreamStopped = { _ in
            CameraStreamWindowController.shared.close()
            ScreenStreamWindowController.shared.close()
            VirtualCameraWriter.shared.setLive(false)
        }
        streamManager.onOutboundFailed = { [weak self] streamId, peer, reason in
            DispatchQueue.main.async {
                guard let self = self else { return }
                if let peer = peer {
                    self.connectionManager.send(message: .streamStop(streamId: streamId, reason: reason), to: peer)
                } else {
                    self.connectionManager.send(message: .streamStop(streamId: streamId, reason: reason))
                }
                self.statusMessage = reason
                self.postOnce(id: "dexolink_capture_failed", title: "Screen sharing could not start", body: reason)
            }
        }
        streamManager.onInputBlocked = { [weak self] peer in
            DispatchQueue.main.async {
                guard let self = self else { return }
                let reason = "Allow DexoLink under System Settings > Privacy & Security > Accessibility to control this Mac."
                if let peer = peer {
                    self.connectionManager.send(message: .error(code: 4020, message: reason), to: peer)
                }
                self.statusMessage = reason
            }
        }
        streamManager.onInputDisabled = { [weak self] peer in
            DispatchQueue.main.async {
                guard let self = self else { return }
                let reason = "To control this Mac, turn on Desktop Mode in DexoLink Settings > Advanced on the Mac."
                if let peer = peer {
                    self.connectionManager.send(message: .error(code: 4022, message: reason), to: peer)
                }
                self.statusMessage = reason
            }
        }
        CameraStreamWindowController.shared.onClose = { [weak self] in
            guard let self = self else { return }
            let streamId = CameraStreamWindowController.shared.viewModel.streamId
            if !streamId.isEmpty {
                self.streamManager.stopStream(streamId: streamId)
                try? self.connectionManager.send(message: .streamStop(streamId: streamId, reason: "User closed camera viewer on Mac"))
                VirtualCameraWriter.shared.setLive(false)
            }
        }
        CameraStreamWindowController.shared.viewModel.onFlipCameraRequested = { [weak self] in
            guard let self = self else { return }
            let streamId = CameraStreamWindowController.shared.viewModel.streamId
            if !streamId.isEmpty {
                let msg = ProtocolMessage.streamRequest(
                    streamId: streamId,
                    streamType: "camera",
                    options: ["action": "switch_camera", "lens": "toggle"]
                )
                try? self.connectionManager.send(message: msg)
            }
        }
        ScreenStreamWindowController.shared.onClose = { [weak self] in
            guard let self = self else { return }
            let streamId = ScreenStreamWindowController.shared.viewModel.streamId
            if !streamId.isEmpty {
                self.streamManager.stopStream(streamId: streamId)
                try? self.connectionManager.send(message: .streamStop(streamId: streamId, reason: "User closed screen mirror viewer on Mac"))
            }
        }
        ScreenStreamWindowController.shared.viewModel.onInput = { [weak self] eventType, x, y, button, key, modifiers, dx, dy, text in
            guard let self = self else { return }
            let streamId = ScreenStreamWindowController.shared.viewModel.streamId
            guard !streamId.isEmpty else { return }
            self.connectionManager.send(message: .desktopInputEvent(streamId: streamId, eventType: eventType, x: x, y: y, button: button,
                                                                    key: key, modifiers: modifiers, dx: dx, dy: dy, text: text))
        }

        if isEnabled {
            // Start advertiser listener
            discoveryService.startAdvertising(port: 52840)

            // Start discovery with an active scanning window
            startDiscovery(showActiveIndicator: true)

            // Periodic background availability refresh (every 60s with 10s tolerance to coalesce CPU wakeups)
            scheduleBackgroundAvailabilityTimer()

            print("Discovery started on \(localIP):\(discoveryService.listeningPort)...")
        } else {
            statusMessage = "DexoLink is Off"
            print("DexoLink initialized in OFF state — network services halted to conserve power")
        }
    }

    func toggleMasterSwitch() {
        setMasterEnabled(!isEnabled)
    }

    func setMasterEnabled(_ enabled: Bool) {
        guard isEnabled != enabled else { return }
        isEnabled = enabled
        UserDefaults.standard.set(enabled, forKey: "dexolink_master_enabled")

        if enabled {
            userExplicitlyDisconnected = false
            statusMessage = "Ready to connect"

            // 1. Restart Advertising / Listener
            discoveryService.startAdvertising(port: 52840)

            // 2. Resume UDP Beacons and start browsing if discoveryEnabled
            if discoveryEnabled {
                startDiscovery(showActiveIndicator: true)
                scheduleBackgroundAvailabilityTimer()
            }
            print("[DexoLink Master Toggle] Turned ON: Networking and discovery activated")
        } else {
            clipboardManager.direction = .disabled
            transferManager.cancelAll()
            connectionManager.disconnect()
            connectedDeviceName = nil
            connectedDeviceId = nil
            pairingPin = nil
            incomingPairingRequest = nil
            continuityManager.incomingActivity = nil

            // 2. Stop Discovery & Browsing
            discoveryService.stopBrowsing()
            isDiscovering = false
            isActivelyScanning = false
            activeScanTimer?.invalidate()
            activeScanTimer = nil

            // 3. Stop Background availability timer
            stopBackgroundAvailabilityTimer()

            // 4. Stop Advertiser & Pause UDP Beacons
            discoveryService.stopAdvertising()
            UDPBeaconService.shared.pauseBroadcasting()

            // 5. Clear discovered devices
            discoveredDevices.removeAll()

            statusMessage = "DexoLink is Off"
            print("[DexoLink Master Toggle] Turned OFF: All network listeners, timers, and sockets halted")
        }

        onMasterStateChanged?(enabled)
    }

    private func scheduleBackgroundAvailabilityTimer() {
        backgroundAvailabilityTimer?.invalidate()
        backgroundAvailabilityTimer = Timer.scheduledTimer(withTimeInterval: 60.0, repeats: true) { [weak self] _ in
            guard let self = self, self.isEnabled, self.discoveryEnabled, !self.connectionState.isConnected else { return }
            self.discoveryService.refreshDeviceAvailability()
        }
        backgroundAvailabilityTimer?.tolerance = 10.0
    }

    private func stopBackgroundAvailabilityTimer() {
        backgroundAvailabilityTimer?.invalidate()
        backgroundAvailabilityTimer = nil
    }

    func startDiscovery(showActiveIndicator: Bool = true) {
        guard isEnabled, discoveryEnabled else { return }
        if showActiveIndicator {
            isActivelyScanning = true
            activeScanTimer?.invalidate()
            activeScanTimer = Timer.scheduledTimer(withTimeInterval: 6.0, repeats: false) { [weak self] _ in
                DispatchQueue.main.async {
                    self?.isActivelyScanning = false
                }
            }
        }
        discoveryService.startBrowsing()
        UDPBeaconService.shared.resumeBroadcasting(activeBurst: true)
        isDiscovering = true
        statusMessage = "Discovery enabled"
    }

    func stopDiscovery() {
        discoveryService.stopBrowsing()
        UDPBeaconService.shared.pauseBroadcasting()
        isDiscovering = false
        isActivelyScanning = false
        activeScanTimer?.invalidate()
        statusMessage = isEnabled ? "Discovery stopped" : "DexoLink is Off"
    }

    func setDiscoveryEnabled(_ enabled: Bool) {
        guard isEnabled else { return }
        discoveryEnabled = enabled
        if enabled {
            startDiscovery(showActiveIndicator: true)
            print("Discovery started — listening for devices & enabling pairing")
        } else {
            stopDiscovery()
            print("Discovery stopped — suppressing pairing notifications")
        }
    }

    func refreshDiscovery() {
        guard isEnabled else {
            setMasterEnabled(true)
            return
        }
        guard discoveryEnabled else {
            setDiscoveryEnabled(true)
            return
        }
        isActivelyScanning = true
        activeScanTimer?.invalidate()
        activeScanTimer = Timer.scheduledTimer(withTimeInterval: 6.0, repeats: false) { [weak self] _ in
            DispatchQueue.main.async {
                self?.isActivelyScanning = false
            }
        }
        discoveryService.refreshBrowsing()
        UDPBeaconService.shared.resumeBroadcasting(activeBurst: true)
        print("Manual discovery rescan initiated")
    }

    static func getLocalIP() -> String? {
        var address: String?
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let firstAddr = ifaddr else { return nil }
        defer { freeifaddrs(ifaddr) }

        for ptr in sequence(first: firstAddr, next: { $0.pointee.ifa_next }) {
            let interface = ptr.pointee
            // Some interfaces (tunnels, for example) have no address at all.
            guard interface.ifa_addr != nil else { continue }
            let addrFamily = interface.ifa_addr.pointee.sa_family
            if addrFamily == UInt8(AF_INET) {
                let flags = Int32(interface.ifa_flags)
                let isUp = (flags & IFF_UP) == IFF_UP
                let isLoopback = (flags & IFF_LOOPBACK) == IFF_LOOPBACK
                if isUp && !isLoopback {
                    let name = String(cString: interface.ifa_name)
                    var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                    if getnameinfo(interface.ifa_addr, socklen_t(interface.ifa_addr.pointee.sa_len),
                                   &hostname, socklen_t(hostname.count),
                                   nil, socklen_t(0), NI_NUMERICHOST) == 0 {
                        let ip = String(cString: hostname)
                        if !ip.isEmpty && ip != "127.0.0.1" {
                            if name.hasPrefix("en") {
                                return ip // Prefer active Wi-Fi or Ethernet
                            }
                            if address == nil {
                                address = ip
                            }
                        }
                    }
                }
            }
        }
        return address
    }

    func applyCameraExtensionStatus(_ status: CameraExtensionManager.Status) {
        switch status {
        case .installed: virtualCameraState = .installed
        case .installing: virtualCameraState = .installing
        case .needsApproval: virtualCameraState = .needsApproval
        case .failed(let msg): virtualCameraState = .failed(msg)
        case .unavailable(let msg): virtualCameraState = CameraExtensionManager.shared.isLegacyPluginInstalled ? .installed : .failed(msg)
        case .notInstalled: virtualCameraState = CameraExtensionManager.shared.isLegacyPluginInstalled ? .installed : .notInstalled
        }
    }

    func refreshPeers() {
        connectedPeers = connectionManager.connectedPeers
        if let primary = connectionManager.primary, primary.isReady {
            connectedDeviceName = primary.deviceName.isEmpty ? connectedDeviceName : primary.deviceName
            connectedDeviceId = primary.deviceId.isEmpty ? connectedDeviceId : primary.deviceId
        }
    }

    /// - Parameter automatic: true when the app reconnects by itself, which never asks a device to pair.
    func connect(to device: DiscoveredDevice, automatic: Bool = false) {
        guard isEnabled else {
            print("Cannot connect: DexoLink is turned OFF")
            return
        }
        if connectionManager.isConnected(toDevice: device.id) {
            return
        }
        if !isMultiplePairedDevicesEnabled && self.connectionState.isConnected {
            print("Replacing the current connection with \(device.name)...")
            self.connectionManager.disconnect()
        }
        userExplicitlyDisconnected = false
        print("Connecting to \(device.name)...")
        statusMessage = "Connecting to \(device.name)..."
        if !automatic { heldDeviceIds.remove(device.id) }
        let endpoint: NWEndpoint
        if let host = device.host, let port = networkPort(device.port), !host.isEmpty {
            endpoint = .hostPort(host: .init(host), port: port)
        } else {
            endpoint = device.endpoint ?? .service(name: device.serviceName ?? device.name, type: "_macdroid._tcp", domain: "local.", interface: nil)
        }
        connectionManager.connect(to: endpoint, userInitiated: !automatic, expectsPaired: device.isPaired)
    }

    /// Nil for anything outside 1...65535. Converting such a number directly would crash the app.
    private func networkPort(_ value: Int?) -> NWEndpoint.Port? {
        guard let value = value, value > 0, let raw = UInt16(exactly: value) else { return nil }
        return NWEndpoint.Port(rawValue: raw)
    }

    func connectToPairedDevice(deviceId: String) {
        guard isEnabled else { return }
        userExplicitlyDisconnected = false
        heldDeviceIds.remove(deviceId)
        let trustedList = TrustStore.shared.getTrustedDevices()
        let trustedDev = trustedList.first(where: { $0.deviceId == deviceId })

        if let matched = discoveredDevices.first(where: {
            $0.id == deviceId ||
            (trustedDev != nil && $0.name.caseInsensitiveCompare(trustedDev!.deviceName) == .orderedSame)
        }) {
            connect(to: matched)
        } else {
            statusMessage = "Searching for \(trustedDev?.deviceName ?? "device") on Wi-Fi..."
            discoveryService.startBrowsing()
            UDPBeaconService.shared.resumeBroadcasting(activeBurst: true)
        }
    }

    /// Ends every session at once: tells each phone why, closes the sockets, stops screen
    /// capture and remote input, and flips the UI to disconnected without waiting on the network.
    func disconnect() {
        heldDeviceIds.formUnion(connectedPeers.map { $0.deviceId }.filter { !$0.isEmpty })
        userExplicitlyDisconnected = true
        clipboardManager.direction = .disabled
        transferManager.cancelAll()
        streamManager.stopAllStreams()
        ScreenStreamWindowController.shared.close()
        CameraStreamWindowController.shared.close()
        VirtualCameraWriter.shared.setLive(false)
        connectionManager.disconnect(notifyPeers: true)
        connectedPeers = []
        connectionState = .disconnected
        connectedDeviceName = nil
        connectedDeviceId = nil
        pairingPin = nil
        incomingPairingRequest = nil
        statusMessage = "Disconnected"
    }

    /// Disconnect button on a device row: ends just that phone when others stay connected.
    func disconnect(deviceId: String) {
        let others = connectedPeers.filter { $0.deviceId != deviceId && $0.isAuthenticated }
        if others.isEmpty { disconnect() } else { disconnectDevice(deviceId) }
    }

    /// Disconnects one phone and keeps the others connected.
    func disconnectDevice(_ deviceId: String) {
        heldDeviceIds.insert(deviceId)
        connectionManager.disconnect(device: deviceId, notifyPeer: true)
        connectedPeers.removeAll { $0.deviceId == deviceId }
        if connectedPeers.isEmpty {
            connectionState = .disconnected
            connectedDeviceName = nil
            connectedDeviceId = nil
            statusMessage = "Disconnected"
        }
    }

    private func postOnce(id: String, title: String, body: String) {
        guard !postedNotices.contains(id) else { return }
        postedNotices.insert(id)
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: id, content: content, trigger: nil))
    }

    func setMultiplePairedDevicesEnabled(_ enabled: Bool) {
        guard isMultiplePairedDevicesEnabled != enabled else { return }
        isMultiplePairedDevicesEnabled = enabled
        UserDefaults.standard.set(enabled, forKey: "dexolink_multiple_paired_devices_enabled")
        TrustStore.shared.isMultiplePairedDevicesEnabled = enabled
        print("[macOS Multiple Paired Devices] Toggled to: \(enabled ? "ON" : "OFF")")
    }

    func toggleMultiplePairedDevices() {
        setMultiplePairedDevicesEnabled(!isMultiplePairedDevicesEnabled)
    }

    public var isVirtualCameraInstalled: Bool {
        virtualCameraState == .installed
    }

    public var virtualCameraStatusText: String {
        switch virtualCameraState {
        case .installed: return "Virtual Camera: ready in Zoom, Meet and Teams"
        case .installing: return "Virtual Camera: installing..."
        case .needsApproval: return "Virtual Camera: approve DexoLink under System Settings > General > Login Items & Extensions"
        case .failed(let msg): return "Virtual Camera: \(msg)"
        case .notInstalled: return "Virtual Camera: not installed"
        }
    }

    public func installVirtualCamera() {
        if CameraExtensionManager.shared.bundledExtensionURL != nil {
            CameraExtensionManager.shared.install()
            return
        }
        if #available(macOS 14.0, *) {
            virtualCameraState = .failed("This build has no camera extension. Rebuild with scripts/package_dmg.sh and a Developer ID.")
            return
        }
        let scriptPath = Bundle.main.bundlePath + "/Contents/Resources/install_virtual_camera.sh"
        let pluginPath = Bundle.main.bundlePath + "/Contents/Resources/DexoLinkCamera.plugin"
        guard FileManager.default.fileExists(atPath: scriptPath) else {
            virtualCameraState = .failed("Camera plugin missing from app bundle")
            return
        }
        let task = Process()
        task.launchPath = "/bin/bash"
        task.arguments = [scriptPath, pluginPath]
        try? task.run()
        DispatchQueue.main.asyncAfter(deadline: .now() + 5) { [weak self] in
            self?.applyCameraExtensionStatus(CameraExtensionManager.shared.status)
        }
    }

    public func openVirtualCameraSettings() {
        CameraExtensionManager.shared.openExtensionSettings()
    }

    func setAutoTypeIncomingEnabled(_ enabled: Bool) {
        isAutoTypeIncomingEnabled = enabled
        UserDefaults.standard.set(enabled, forKey: "dexolink_auto_type_incoming_enabled")
        if enabled && !KeystrokeTyper.isTrusted {
            KeystrokeTyper.requestAccess()
            statusMessage = "Typing at cursor needs Accessibility access in System Settings > Privacy & Security > Accessibility"
        }
    }

    func typeClipboardAtCursor() {
        if !KeystrokeTyper.isTrusted {
            KeystrokeTyper.requestAccess()
            statusMessage = "Grant Accessibility access to let DexoLink type into other apps"
            return
        }
        statusMessage = "Typing clipboard into the active app in 2 seconds..."
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) { [weak self] in
            let ok = KeystrokeTyper.typeClipboardAtCursor()
            self?.statusMessage = ok ? "Typed clipboard text as keystrokes" : "Clipboard has no text to type"
        }
    }

    func captureScreenText() {
        statusMessage = "Select a screen region to read its text..."
        ScreenTextRecognizer.captureRegionAndRecognize { [weak self] result in
            guard let self = self else { return }
            switch result {
            case .success(let text):
                self.clipboardManager.applyTextToPasteboard(text)
                self.clipboardManager.addToHistory(text: text, isOutgoing: true)
                self.clipboardHistory = self.clipboardManager.history
                self.lastSyncedClipboardSnippet = text
                self.statusMessage = "Captured \(text.count) characters of screen text"
                if self.connectionState.isConnected {
                    self.pushClipboardText(text)
                }
            case .failure(let error):
                if case ScreenTextRecognizer.RecognizerError.cancelled = error {
                    self.statusMessage = "Screen text capture cancelled"
                } else if case ScreenTextRecognizer.RecognizerError.noText = error {
                    self.statusMessage = "No readable text found in that region"
                } else {
                    self.statusMessage = "Text capture failed: \(error.localizedDescription)"
                }
            }
        }
    }

    func recognizeClipboardImageText() {
        ScreenTextRecognizer.recognizeClipboardImage { [weak self] result in
            guard let self = self else { return }
            if case .success(let text) = result {
                self.clipboardManager.applyTextToPasteboard(text)
                self.clipboardManager.addToHistory(text: text, isOutgoing: true)
                self.clipboardHistory = self.clipboardManager.history
                self.statusMessage = "Extracted \(text.count) characters from the clipboard image"
                if self.connectionState.isConnected { self.pushClipboardText(text) }
            } else {
                self.statusMessage = "No text found in the clipboard image"
            }
        }
    }

    private func pushClipboardText(_ text: String) {
        let seq = Int(Date().timeIntervalSince1970) % 100000
        let hash = CryptoKit.SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
        connectionManager.send(message: .clipboardPush(sequenceNumber: seq, content: text, id: UUID().uuidString, hash: hash, originDeviceId: clipboardManager.getDeviceId(), timestamp: Int64(Date().timeIntervalSince1970 * 1000)))
    }

    func setCameraSharingEnabled(_ enabled: Bool) {
        guard isCameraSharingEnabled != enabled else { return }
        if enabled {
            isCameraSharingEnabled = true
            streamManager.isCameraSharingEnabled = true
            streamManager.checkCameraPermission { [weak self] granted in
                if !granted {
                    self?.statusMessage = "Camera permission required for Camera Sharing. Please grant access in System Settings."
                }
            }
        } else {
            isCameraSharingEnabled = false
            streamManager.isCameraSharingEnabled = false
        }
        print("[macOS Camera Sharing] Toggled to: \(enabled ? "ON" : "OFF")")
    }

    func requestRemoteCameraStream(from deviceId: String? = nil) {
        guard isEnabled else { return }
        guard let peer = targetPeer(deviceId) else {
            statusMessage = "Connect to your device first"
            return
        }
        let streamId = UUID().uuidString
        statusMessage = "Requesting camera stream from \(peer.deviceName)..."
        streamManager.registerActiveStream(streamId: streamId, type: .camera)
        connectionManager.bindStream(streamId, to: peer)
        VirtualCameraWriter.shared.setLive(true)
        CameraStreamWindowController.shared.showStream(streamId: streamId, deviceName: peer.deviceName)
        connectionManager.send(message: .streamRequest(streamId: streamId, streamType: "camera", options: ["direction": "outgoing", "sender": "mac", "action": "request_stream"]), to: peer)
    }

    private func targetPeer(_ deviceId: String?) -> PeerConnection? {
        if let id = deviceId, let p = connectionManager.peer(forDevice: id), p.isAuthenticated { return p }
        if let p = connectionManager.primary, p.isReady, p.isAuthenticated { return p }
        return nil
    }

    func startSharingMacCameraToRemote(to deviceId: String? = nil) {
        guard isEnabled else { return }
        guard let peer = targetPeer(deviceId) else {
            statusMessage = "Connect to your device first"
            return
        }
        let streamId = UUID().uuidString
        statusMessage = "Streaming Mac camera to \(peer.deviceName)..."
        setCameraSharingEnabled(true)
        connectionManager.bindStream(streamId, to: peer)
        _ = streamManager.handleIncomingStreamRequest(streamId: streamId, streamType: "camera", options: ["direction": "incoming"], from: peer)
        let myName = Host.current().localizedName ?? "MacBook"
        connectionManager.send(message: .streamRequest(streamId: streamId, streamType: "camera", options: ["direction": "outgoing", "sender": "mac", "senderName": myName, "deviceType": "laptop"]), to: peer)
    }

    func requestRemoteScreenStream(from deviceId: String? = nil) {
        guard isEnabled else { return }
        guard let peer = targetPeer(deviceId) else {
            statusMessage = "Connect to your device first"
            return
        }
        let streamId = UUID().uuidString
        statusMessage = "Requesting display mirror from \(peer.deviceName)..."
        streamManager.registerActiveStream(streamId: streamId, type: .screen)
        connectionManager.bindStream(streamId, to: peer)
        ScreenStreamWindowController.shared.showStream(streamId: streamId, deviceName: peer.deviceName)
        connectionManager.send(message: .streamRequest(streamId: streamId, streamType: "screen", options: ["direction": "outgoing", "sender": "mac", "action": "request_stream", "codec": "h264", "maxEdge": "1280"]), to: peer)
    }

    func startSharingMacScreenToRemote(to deviceId: String? = nil) {
        guard isEnabled else { return }
        guard let peer = targetPeer(deviceId) else {
            statusMessage = "Connect to your device first"
            return
        }
        setScreenSharingEnabled(true)
        statusMessage = "Open Remote Desktop on \(peer.deviceName) to view this Mac"
        let myName = Host.current().localizedName ?? "MacBook"
        connectionManager.send(message: .streamRequest(streamId: UUID().uuidString, streamType: "screen", options: ["direction": "outgoing", "sender": "mac", "senderName": myName, "deviceType": "laptop"]), to: peer)
    }

    func inferDeviceType(from name: String) -> String {
        let lower = name.lowercased()
        if lower.contains("iphone") { return "iphone" }
        if lower.contains("ipad") { return "ipad" }
        if lower.contains("windows") || lower.contains("pc") { return "windows" }
        if lower.contains("mac") || lower.contains("macbook") || lower.contains("imac") { return "mac" }
        return "android"
    }

    func setScreenSharingEnabled(_ enabled: Bool) {
        guard isScreenSharingEnabled != enabled else { return }
        if enabled {
            isScreenSharingEnabled = true
            streamManager.isScreenSharingEnabled = true
            let granted = streamManager.checkScreenCapturePermission()
            if !granted {
                statusMessage = "Screen Recording permission required for Screen Sharing."
            }
        } else {
            isScreenSharingEnabled = false
            streamManager.isScreenSharingEnabled = false
        }
        print("[macOS Screen Sharing] Toggled to: \(enabled ? "ON" : "OFF")")
    }

    func setDesktopModeEnabled(_ enabled: Bool) {
        guard isDesktopModeEnabled != enabled else { return }
        if enabled {
            isDesktopModeEnabled = true
            streamManager.isDesktopModeEnabled = true
            let granted = streamManager.checkAccessibilityPermission()
            if !granted {
                statusMessage = "Accessibility permission required for Desktop Mode input control."
            }
        } else {
            isDesktopModeEnabled = false
            streamManager.isDesktopModeEnabled = false
        }
        print("[macOS Desktop Mode (beta)] Toggled to: \(enabled ? "ON" : "OFF")")
    }

    func unpair(deviceId: String? = nil) {
        if let id = deviceId {
            if let peer = connectionManager.peer(forDevice: id) {
                connectionManager.send(message: .unpair, to: peer)
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { [weak self] in
                    self?.connectionManager.disconnect(peer: peer, reason: "unpaired")
                }
            }
            TrustStore.shared.unpairDevice(deviceId: id)
            statusMessage = "Unpaired device"
        } else {
            let pairedName = TrustStore.shared.getPairedDevice()?.deviceName ?? (connectedDeviceName ?? "Device")
            userExplicitlyDisconnected = true
            clipboardManager.direction = .disabled
            transferManager.cancelAll()
            connectionManager.send(message: .unpair)
            TrustStore.shared.unpairDevice()
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { [weak self] in
                self?.connectionManager.disconnect()
            }
            connectedDeviceName = nil
            connectedDeviceId = nil
            pairingPin = nil
            statusMessage = "Unpaired from \(pairedName)"
        }
        refreshPeers()
    }

    func sendPing() {
        pingStartTime = Date()
        connectionManager.sendPing()
    }

    func sendClipboard() {
        let pasteboard = NSPasteboard.general
        guard let rawText = pasteboard.string(forType: .string), !rawText.isEmpty else {
            statusMessage = "Mac clipboard is empty"
            return
        }
        let text = isEnhancedClipboardEnabled ? EnhancedClipboardHelper.sanitizePlainText(rawText) : rawText
        let seq = Int(Date().timeIntervalSince1970) % 100000
        let eventId = UUID().uuidString
        let hash = CryptoKit.SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
        let originId = clipboardManager.getDeviceId()
        connectionManager.send(message: .clipboardPush(
            sequenceNumber: seq,
            content: text,
            id: eventId,
            hash: hash,
            originDeviceId: originId,
            timestamp: Int64(Date().timeIntervalSince1970 * 1000)
        ))
        statusMessage = "Clipboard sent to \(connectedDeviceName ?? "Android")"
        print("Clipboard pushed: \(text.count) chars (hash: \(hash.prefix(8)))")
    }

    func connectDirect(host: String, port: Int) {
        guard isEnabled else {
            print("Cannot direct connect: DexoLink is turned OFF")
            return
        }
        if !isMultiplePairedDevicesEnabled && self.connectionState.isConnected {
            print("Already connected, skipping direct connect")
            return
        }
        guard let endpointPort = networkPort(port), !host.isEmpty else {
            statusMessage = "\(host):\(port) isn't a valid address"
            return
        }
        userExplicitlyDisconnected = false
        print("Connecting directly to \(host):\(port)...")
        statusMessage = "Connecting to \(host):\(port)..."
        connectionManager.connect(to: .hostPort(host: .init(host), port: endpointPort))
    }

    private var pendingOutgoingFiles: [URL] = []

    /// Sends dropped or chosen items, expanding folders. Files dropped while the phone is
    /// away are held and sent the moment it reconnects.
    func sendFiles(_ urls: [URL]) {
        let files = urls.flatMap(expandForSending)
        guard !files.isEmpty else { return }
        if connectionManager.authenticatedPeers.isEmpty {
            pendingOutgoingFiles.append(contentsOf: files)
            statusMessage = files.count == 1 ? "\(files[0].lastPathComponent) will send when your phone connects" : "\(files.count) files will send when your phone connects"
            if let paired = TrustStore.shared.getPairedDevice() {
                heldDeviceIds.remove(paired.deviceId)
                connectToPairedDevice(deviceId: paired.deviceId)
            }
            return
        }
        files.forEach { sendFile(url: $0) }
    }

    private func flushPendingFiles() {
        guard !pendingOutgoingFiles.isEmpty, !connectionManager.authenticatedPeers.isEmpty else { return }
        let files = pendingOutgoingFiles
        pendingOutgoingFiles.removeAll()
        files.forEach { sendFile(url: $0) }
    }

    private func expandForSending(_ url: URL) -> [URL] {
        var isDir: ObjCBool = false
        guard FileManager.default.fileExists(atPath: url.path, isDirectory: &isDir) else { return [] }
        guard isDir.boolValue else { return [url] }
        let keys: [URLResourceKey] = [.isRegularFileKey]
        guard let walker = FileManager.default.enumerator(at: url, includingPropertiesForKeys: keys, options: [.skipsHiddenFiles, .skipsPackageDescendants]) else { return [] }
        return walker.compactMap { $0 as? URL }.filter { (try? $0.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true }
    }

    func sendFile(url: URL, to deviceId: String? = nil) {
        transferManager.sendFile(url: url, to: deviceId.flatMap { connectionManager.peer(forDevice: $0) })
    }

    func cancelTransfer(id: String) {
        transferManager.cancelTransfer(id: id)
        if activeTransfer?.id == id {
            activeTransfer = nil
        }
        recentTransfers = transferManager.completedTransfers
    }

    func pauseTransfer(id: String) {
        transferManager.pauseTransfer(id: id)
    }

    func unpauseTransfer(id: String) {
        transferManager.unpauseTransfer(id: id)
    }

    func resumeTransfer(id: String) {
        transferManager.resumeTransfer(id: id)
    }

    // MARK: - Transfer History Deletion (Safe: files and pairing preserved)
    func deleteTransferHistoryItem(id: String) {
        transferManager.deleteCompletedTransfer(id: id)
        recentTransfers = transferManager.completedTransfers
    }

    func deleteTransferHistoryItems(ids: Set<String>) {
        transferManager.deleteCompletedTransfers(ids: ids)
        recentTransfers = transferManager.completedTransfers
    }

    func clearTransferHistory() {
        transferManager.clearCompletedTransfers()
        recentTransfers.removeAll()
    }

    // MARK: - Clipboard History Deletion (Safe: files and pairing preserved)
    func deleteClipboardHistoryItem(id: String) {
        clipboardManager.deleteItem(id: id)
        clipboardHistory = clipboardManager.history
    }

    func deleteClipboardHistoryItems(ids: Set<String>) {
        clipboardManager.deleteItems(ids: ids)
        clipboardHistory = clipboardManager.history
    }

    func clearClipboardHistory() {
        clipboardManager.clearHistory()
        clipboardHistory.removeAll()
    }

    func setEnhancedClipboardEnabled(_ enabled: Bool) {
        clipboardManager.isEnhancedClipboardEnabled = enabled
        isEnhancedClipboardEnabled = enabled
        print("[macOS Enhanced Clipboard] Toggled to: \(enabled ? "ON" : "OFF")")
    }

    func applyClipboardSyncDirection() {
        if isClipboardSyncEnabled, !connectionManager.authenticatedPeers.isEmpty {
            clipboardManager.direction = .bidirectional
            clipboardManager.flushPendingQueue()
        } else {
            clipboardManager.direction = .disabled
        }
    }

    func setClipboardSyncEnabled(_ enabled: Bool) {
        guard isClipboardSyncEnabled != enabled else { return }
        isClipboardSyncEnabled = enabled
        UserDefaults.standard.set(enabled, forKey: "dexolink_clipboard_sync_enabled")
        applyClipboardSyncDirection()
        print("[macOS Auto Clipboard Sync] Toggled to: \(enabled ? "ON" : "OFF")")
    }

    func toggleClipboardSync() {
        setClipboardSyncEnabled(!isClipboardSyncEnabled)
    }

    func setAutoPasteAtCursorEnabled(_ enabled: Bool) {
        guard isAutoPasteAtCursorEnabled != enabled else { return }
        isAutoPasteAtCursorEnabled = enabled
        UserDefaults.standard.set(enabled, forKey: "dexolink_auto_paste_at_cursor_enabled")
        if enabled {
            // Check Accessibility permission — required ONLY for Auto-Paste keystroke simulation.
            // Clipboard sync (Android ↔ Mac) works without this permission.
            let trusted = AXIsProcessTrusted()
            if !trusted {
                statusMessage = "Auto-Paste needs Accessibility access in System Settings → Privacy & Security → Accessibility. Clipboard sync continues working without it."
                // Open System Preferences so the user can grant access with one click
                if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
                    NSWorkspace.shared.open(url)
                }
            }
        }
        print("[macOS Settings] Auto-Paste at Cursor toggled: \(enabled ? "ON" : "OFF")")
    }

    func setClipboardNotificationEnabled(_ enabled: Bool) {
        guard isClipboardNotificationEnabled != enabled else { return }
        isClipboardNotificationEnabled = enabled
        UserDefaults.standard.set(enabled, forKey: "dexolink_clipboard_notification_enabled")
        print("[macOS Settings] Clipboard Notification toggled: \(enabled ? "ON" : "OFF")")
    }

    func simulatePasteKeystroke() {
        // Auto-Paste at Cursor uses CGEvent to simulate ⌘V into the frontmost app.
        // This feature REQUIRES macOS Accessibility permission (System Settings → Privacy
        // & Security → Accessibility). Without it, the keystroke is silently dropped by
        // the OS security sandbox.
        //
        // IMPORTANT: Clipboard sync (Android ↔ Mac) works WITHOUT Accessibility.
        // Accessibility is ONLY needed for the optional "Auto-Paste at Cursor" feature.
        // If permission is not granted, the clipboard is still written to NSPasteboard
        // and the user can paste manually with ⌘V — no data is lost.
        let trusted = AXIsProcessTrusted()
        guard trusted else {
            print("[macOS Auto-Paste] Skipped: Accessibility permission not granted. " +
                  "Clipboard was still written to NSPasteboard — paste manually with ⌘V. " +
                  "Grant access in System Settings → Privacy & Security → Accessibility to enable Auto-Paste.")
            return
        }

        // Small delay to ensure the active destination window is focused and pasteboard committed
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) {
            let src = CGEventSource(stateID: .combinedSessionState)
            // Virtual key code 0x09 is 'v' in US ANSI layout
            guard let vDown = CGEvent(keyboardEventSource: src, virtualKey: 0x09, keyDown: true),
                  let vUp = CGEvent(keyboardEventSource: src, virtualKey: 0x09, keyDown: false) else {
                return
            }
            vDown.flags = .maskCommand
            vUp.flags = .maskCommand

            vDown.post(tap: .cghidEventTap)
            vUp.post(tap: .cghidEventTap)
            print("[macOS Auto-Paste] Simulated Cmd+V keystroke at active cursor")
        }
    }

    func showClipboardNotification(text: String) {
        guard isClipboardNotificationEnabled else { return }
        let peer = self.connectedDeviceName ?? "Android"
        let snippet = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let preview = snippet.count > 50 ? String(snippet.prefix(50)) + "..." : snippet

        let content = UNMutableNotificationContent()
        content.title = "📋 Clipboard Synced"
        content.subtitle = "From \(peer)"
        content.body = "\"\(preview)\"\nReady to paste (⌘V)"
        content.categoryIdentifier = "CLIPBOARD_SYNC_CATEGORY"

        let request = UNNotificationRequest(identifier: "dexolink_clipboard_\(UUID().uuidString)", content: content, trigger: nil)
        UNUserNotificationCenter.current().add(request) { error in
            if let error = error {
                print("[Clipboard Notification] Error: \(error.localizedDescription)")
            }
        }
    }

    func setDeviceNotificationsEnabled(_ enabled: Bool) {
        guard isDeviceNotificationsEnabled != enabled else { return }
        isDeviceNotificationsEnabled = enabled
        UserDefaults.standard.set(enabled, forKey: "dexolink_device_notifications_enabled")
        print("[macOS Device Notifications] Toggled to: \(enabled ? "ON" : "OFF")")
    }

    func toggleDeviceNotifications() {
        setDeviceNotificationsEnabled(!isDeviceNotificationsEnabled)
    }

    func sendDeviceNotification(appName: String, title: String, text: String) {
        guard connectionState.isConnected else { return }
        let id = UUID().uuidString
        let timestamp = Int64(Date().timeIntervalSince1970 * 1000)
        let originDeviceId = CryptoService.shared.deviceId
        let msg = ProtocolMessage.deviceNotification(
            id: id,
            appName: appName,
            title: title,
            text: text,
            timestamp: timestamp,
            packageName: "com.apple.macOS",
            originDeviceId: originDeviceId
        )
        connectionManager.send(message: msg)
    }

    func removeDiscoveredDevice(id: String) {
        discoveryService.removeDevice(id: id)
        discoveredDevices.removeAll(where: { $0.id == id })
    }

    func acceptIncomingPairing() {
        guard let req = incomingPairingRequest else { return }
        let peerName = req.peerName
        // Only the device that asked, on the connection it asked on, can become trusted.
        guard let peer = connectionManager.peer(withId: req.peerSessionId), peer.isReady else {
            pairingManager.rejectPairing()
            incomingPairingRequest = nil
            pairingPin = nil
            statusMessage = "\(peerName) disconnected before pairing finished"
            return
        }
        pairingManager.confirmPairing()
        TrustStore.shared.updateFingerprint(deviceId: peer.deviceId, fingerprint: peer.fingerprint)
        connectionManager.markAuthenticated(peer)
        connectionManager.settleDuplicates(of: peer)
        connectionManager.send(message: .pairResponse(accepted: true, publicKey: CryptoService.shared.publicKeyBase64), to: peer)
        incomingPairingRequest = nil
        pairingPin = nil
        applyClipboardSyncDirection()
        statusMessage = "Connected to \(peerName) (Paired)"
        if !isMultiplePairedDevicesEnabled {
            discoveryService.stopBrowsing()
            isActivelyScanning = false
        }
        refreshPeers()
    }

    func rejectIncomingPairing() {
        guard let req = incomingPairingRequest else { return }
        let peerName = req.peerName
        if let peer = connectionManager.peer(withId: req.peerSessionId) {
            connectionManager.send(message: .pairResponse(accepted: false, publicKey: "", reason: "Pairing was rejected on Mac"), to: peer)
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { [weak self] in
                self?.connectionManager.disconnect(peer: peer, reason: "pairing rejected")
            }
        }
        incomingPairingRequest = nil
        pairingPin = nil
        
        // If pairing is rejected or fails, continue scanning until pairing succeeds or user clicks Stop!
        if self.discoveryEnabled {
            self.discoveryService.startBrowsing()
            self.isActivelyScanning = true
            self.statusMessage = "Pairing rejected. Continuing scanning..."
        } else {
            self.statusMessage = "Pairing rejected."
        }
        print("Rejected pairing with \(peerName) — continuing discovery if enabled")
    }
}

extension AppState: DiscoveryServiceDelegate {
    func discoveryService(_ service: DiscoveryService, didDiscover devices: [DiscoveredDevice]) {
        guard self.isEnabled else { return }
        DispatchQueue.main.async {
            // Filter out self if discovered
            let myName = Host.current().localizedName ?? "MacBook"
            let myId = CryptoService.shared.deviceId
            self.discoveredDevices = devices.filter { dev in
                if dev.id == myId { return false }
                if dev.name.trimmingCharacters(in: .whitespacesAndNewlines).caseInsensitiveCompare(myName.trimmingCharacters(in: .whitespacesAndNewlines)) == .orderedSame {
                    return false
                }
                return true
            }

            if self.isEnabled, self.discoveryEnabled, !self.userExplicitlyDisconnected {
                let trusted = TrustStore.shared.getTrustedDevices()
                let candidates = self.discoveredDevices.filter { dev in
                    dev.isOnline && trusted.contains(where: { $0.deviceId == dev.id || $0.deviceName.caseInsensitiveCompare(dev.name) == .orderedSame })
                        && !self.connectionManager.isConnected(toDevice: dev.id)
                        && !self.heldDeviceIds.contains(dev.id)
                }
                if self.isMultiplePairedDevicesEnabled {
                    for dev in candidates { self.connect(to: dev, automatic: true) }
                } else if case .disconnected = self.connectionState, let matched = candidates.first {
                    print("Discovered paired online device: \(matched.name), auto-connecting...")
                    self.connect(to: matched, automatic: true)
                }
            }
        }
    }

    func discoveryService(_ service: DiscoveryService, didReceiveIncomingConnection connection: NWConnection) {
        guard self.isEnabled else {
            print("Rejecting incoming connection because DexoLink is turned OFF")
            connection.cancel()
            return
        }
        print("Accepting incoming connection from: \(connection.endpoint)")
        connectionManager.accept(connection: connection)
    }
}

extension AppState: ConnectionManagerDelegate {
    func connectionManager(_ manager: ConnectionManager, didChangeState state: ConnectionState) {
        DispatchQueue.main.async {
            self.connectionState = state
            self.refreshPeers()
            switch state {
            case .connected:
                self.statusMessage = "Connected. Handshaking..."
                self.applyClipboardSyncDirection()
            case .authenticated:
                self.applyClipboardSyncDirection()
                self.flushPendingFiles()
                let names = self.connectedPeers.filter { $0.isAuthenticated }.map { $0.deviceName }
                self.statusMessage = names.count > 1 ? "Connected to \(names.count) devices" : "Connected to \(names.first ?? self.connectedDeviceName ?? "Device") (Paired)"
                if !self.isMultiplePairedDevicesEnabled {
                    self.discoveryService.stopBrowsing()
                    UDPBeaconService.shared.pauseBroadcasting()
                    self.isActivelyScanning = false
                }
            case .transferring:
                self.statusMessage = "Transferring..."
            case .disconnected:
                self.connectedDeviceName = nil
                self.connectedDeviceId = nil
                self.pairingPin = nil
                self.incomingPairingRequest = nil
                self.statusMessage = self.isEnabled ? "Disconnected" : "DexoLink is Off"
                self.clipboardManager.direction = .disabled
                if self.isEnabled && self.discoveryEnabled {
                    UDPBeaconService.shared.resumeBroadcasting(activeBurst: true)
                    self.discoveryService.startBrowsing()
                    self.isActivelyScanning = true
                }
            case .failed(let err):
                self.connectedDeviceId = nil
                self.pairingPin = nil
                self.incomingPairingRequest = nil
                self.statusMessage = self.isEnabled ? "Connection failed: \(err.localizedDescription)" : "DexoLink is Off"
                self.clipboardManager.direction = .disabled
                if self.isEnabled && self.discoveryEnabled {
                    UDPBeaconService.shared.resumeBroadcasting(activeBurst: true)
                    self.discoveryService.startBrowsing()
                    self.isActivelyScanning = true
                }
            case .connecting:
                self.statusMessage = "Connecting..."
            }
        }
    }

    func connectionManager(_ manager: ConnectionManager, peerDidConnect peer: PeerConnection) {
        let myName = Host.current().localizedName ?? "MacBook"
        manager.send(message: .hello(version: 3, deviceId: CryptoService.shared.deviceId, deviceName: myName, caps: PeerCaps.local, platform: "mac"), to: peer)
        refreshPeers()
    }

    func connectionManager(_ manager: ConnectionManager, peerDidDisconnect peer: PeerConnection, reason: String?) {
        let stillConnected = connectionManager.isConnected(toDevice: peer.deviceId)
        transferManager.failTransfers(for: peer, deviceGone: peer.isAuthenticated && !stillConnected)
        streamManager.stopStreams(for: peer)
        if incomingPairingRequest?.peerSessionId == peer.id {
            incomingPairingRequest = nil
            pairingPin = nil
        }
        if !peer.deviceName.isEmpty {
            print("Peer \(peer.deviceName) disconnected\(reason.map { ": \($0)" } ?? "")")
        }
        refreshPeers()
        reconnectAfterDrop(peer, reason: reason)
    }

    /// A network blip shouldn't wait for the next mDNS announcement: retry the phone right away.
    private func reconnectAfterDrop(_ peer: PeerConnection, reason: String?) {
        let deliberate = ["closed by", "disconnected", "unpaired", "duplicate", "identity", "rejected"]
        let text = (reason ?? "").lowercased()
        guard peer.isAuthenticated, !peer.deviceId.isEmpty, !deliberate.contains(where: { text.contains($0) }),
              !heldDeviceIds.contains(peer.deviceId), !userExplicitlyDisconnected, isEnabled else { return }
        let deviceId = peer.deviceId
        for delay in [0.4, 1.5, 4.0] {
            DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
                guard let self = self, !self.connectionManager.isConnected(toDevice: deviceId),
                      !self.heldDeviceIds.contains(deviceId), !self.userExplicitlyDisconnected else { return }
                if let dev = self.discoveredDevices.first(where: { $0.id == deviceId }) {
                    self.connect(to: dev, automatic: true)
                }
            }
        }
    }

    func connectionManagerPeersDidChange(_ manager: ConnectionManager) {
        refreshPeers()
    }

    func connectionManager(_ manager: ConnectionManager, didReceiveMessage message: ProtocolMessage, from peer: PeerConnection) {
        switch message {
        case .fileChunkBinary, .fileChunk:
            guard peer.isAuthenticated else { return }
            transferManager.handleMessage(message, from: peer)
            return
        case let .streamFrameBinary(streamId, _, codec, width, height, keyframe, bytes):
            guard peer.isAuthenticated else { return }
            streamManager.handleIncomingFrame(streamId: streamId, codec: codec, width: width, height: height, keyframe: keyframe, bytes: bytes)
            return
        case let .streamFrame(streamId, sequence, format, width, height, data, _):
            guard peer.isAuthenticated else { return }
            streamManager.handleIncomingStreamFrame(streamId: streamId, sequence: sequence, format: format, width: width, height: height, data: data)
            return
        default:
            break
        }
        DispatchQueue.main.async { [weak self] in
            self?.handleProtocolMessage(message, from: peer)
        }
    }

    private func admit(_ peer: PeerConnection) -> Bool {
        if !isMultiplePairedDevicesEnabled {
            if let other = connectedPeers.first(where: { $0.id != peer.id && $0.isAuthenticated && $0.deviceId != peer.deviceId }) {
                connectionManager.send(message: .error(code: ConnectionManager.errorSingleDevice, message: "This Mac is connected to \(other.deviceName). Enable Multiple Paired Devices on the Mac to connect more devices."), to: peer)
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { [weak self] in
                    self?.connectionManager.disconnect(peer: peer, reason: "single device mode")
                }
                return false
            }
        }
        return true
    }

    private enum PeerTrust { case trusted, unknown, mismatch }

    /// Decides trust from the TLS certificate the peer proved it owns. Device ids and names are
    /// announced on the network, so matching those alone would let anyone pose as the paired phone.
    private func checkTrust(_ peer: PeerConnection) -> PeerTrust {
        guard !peer.fingerprint.isEmpty else { return .unknown }
        if let pinned = TrustStore.shared.device(withFingerprint: peer.fingerprint) {
            TrustStore.shared.changeDeviceId(from: pinned.deviceId, to: peer.deviceId)
            return .trusted
        }
        guard let known = TrustStore.shared.getTrustedDevices().first(where: { $0.deviceId == peer.deviceId }) else { return .unknown }
        if (known.certFingerprint ?? "").isEmpty {
            // Paired by a version that didn't store certificates yet: remember it now.
            TrustStore.shared.updateFingerprint(deviceId: peer.deviceId, fingerprint: peer.fingerprint)
            return .trusted
        }
        return .mismatch
    }

    private func refuseIdentity(_ peer: PeerConnection) {
        print("[TLS] Identity mismatch for \(peer.deviceName): certificate changed since pairing")
        connectionManager.send(message: .error(code: ConnectionManager.errorIdentityMismatch, message: "Certificate does not match the device paired earlier. Unpair and pair again."), to: peer)
        statusMessage = "Refused \(peer.deviceName): its security certificate changed. Unpair and pair again."
        let content = UNMutableNotificationContent()
        content.title = "Connection refused: \(peer.deviceName)"
        content.body = "This device presented a different certificate than when it was paired. Unpair and pair again if you trust it."
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "dexolink_identity_\(peer.deviceId)", content: content, trigger: nil))
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { [weak self] in
            self?.connectionManager.disconnect(peer: peer, reason: "identity mismatch")
        }
    }

    /// Shared start of HELLO and HELLO_ACK: records who the peer says it is and checks that claim.
    /// Returns nil when the connection was refused, otherwise whether it is a paired device.
    private func identify(_ peer: PeerConnection, deviceId: String, deviceName: String, caps: [String], platform: String) -> Bool? {
        // The id can't be empty, ours, or change during a session.
        guard !deviceId.isEmpty, deviceId != CryptoService.shared.deviceId, peer.deviceId.isEmpty || peer.deviceId == deviceId else {
            connectionManager.disconnect(peer: peer, reason: "invalid device id")
            return nil
        }
        connectionManager.updatePeer(peer, deviceId: deviceId, deviceName: String(deviceName.prefix(100)), caps: caps, platform: platform)
        let trusted: Bool
        switch peer.isAuthenticated ? .trusted : checkTrust(peer) {
        case .trusted:
            trusted = true
        case .unknown:
            trusted = false
        case .mismatch:
            refuseIdentity(peer)
            return nil
        }
        if trusted {
            connectionManager.settleDuplicates(of: peer)
        } else if connectionManager.isConnected(toDevice: deviceId) {
            // An unproven connection must never push out the real one.
            connectionManager.disconnect(peer: peer, reason: "duplicate session")
            return nil
        }
        guard admit(peer) else { return nil }
        if trusted || connectionManager.authenticatedPeers.isEmpty {
            connectedDeviceName = peer.deviceName
            connectedDeviceId = deviceId
            connectedDeviceType = discoveredDevices.first(where: { $0.id == deviceId })?.deviceType ?? inferDeviceType(from: deviceName)
        }
        return trusted
    }

    private func handleProtocolMessage(_ message: ProtocolMessage, from peer: PeerConnection) {
        let myName = Host.current().localizedName ?? "MacBook"
        // Everything except the handshake requires a paired, authenticated session.
        guard peer.isAuthenticated || message.isHandshake else {
            print("Ignoring \(message) from unpaired peer \(peer.address)")
            return
        }
        switch message {
        case let .hello(_, deviceId, deviceName, caps, platform):
            guard let trusted = identify(peer, deviceId: deviceId, deviceName: deviceName, caps: caps, platform: platform) else { return }
            if trusted && peer.isIncoming {
                // The phone reconnected on purpose, so earlier disconnects no longer count.
                heldDeviceIds.remove(deviceId)
                userExplicitlyDisconnected = false
            }
            connectionManager.send(message: .helloAck(version: 3, deviceId: CryptoService.shared.deviceId, deviceName: myName, paired: trusted, caps: PeerCaps.local, platform: "mac"), to: peer)
            if trusted {
                connectionManager.markAuthenticated(peer)
                statusMessage = "Paired with \(deviceName) (Trusted) • Syncing"
                applyClipboardSyncDirection()
            } else {
                statusMessage = "Handshaking with \(deviceName)..."
            }
            refreshPeers()

        case let .helloAck(_, deviceId, deviceName, paired, caps, platform):
            guard let trusted = identify(peer, deviceId: deviceId, deviceName: deviceName, caps: caps, platform: platform) else { return }
            // The peer saying "we are paired" is not proof: this Mac must know its certificate too.
            if paired && trusted {
                connectionManager.markAuthenticated(peer)
                statusMessage = "Connected to \(deviceName) • Syncing"
                applyClipboardSyncDirection()
            } else if !peer.isIncoming {
                if !peer.userInitiated || (peer.expectsPairedDevice && !trusted) {
                    // Never ask an unexpected device to pair; whoever answers would become trusted.
                    peer.isAuthenticated = false
                    heldDeviceIds.insert(deviceId)
                    connectionManager.disconnect(peer: peer, reason: "not paired")
                    statusMessage = trusted
                        ? "\(deviceName) is no longer paired with this Mac. Click Connect to pair again."
                        : "\(deviceName) isn't the device you paired earlier. Unpair it, then pair again."
                } else if !discoveryEnabled {
                    print("Discovery is stopped: not pairing with \(deviceName)")
                } else if isMultiplePairedDevicesEnabled || !TrustStore.shared.hasPairedDevice() || trusted {
                    statusMessage = "Pairing request sent to \(deviceName)..."
                    peer.isAuthenticated = false
                    peer.isPairing = true
                    peer.pairRequestSent = true
                    connectionManager.send(message: .pairRequest(publicKey: CryptoService.shared.publicKeyBase64), to: peer)
                } else {
                    statusMessage = "Already paired with \(TrustStore.shared.getPairedDevice()?.deviceName ?? "another device"). Enable Multiple Paired Devices to add \(deviceName)."
                }
            }
            refreshPeers()

        case let .pairRequest(publicKey):
            let peerName = peer.deviceName.isEmpty ? "Device" : peer.deviceName
            let peerId = peer.deviceId
            guard !peerId.isEmpty else {
                connectionManager.disconnect(peer: peer, reason: "pairing request before hello")
                return
            }
            if let current = incomingPairingRequest, current.peerSessionId != peer.id, connectionManager.peer(withId: current.peerSessionId) != nil {
                connectionManager.send(message: .pairResponse(accepted: false, publicKey: "", reason: "Another device is being paired right now. Try again in a moment."), to: peer)
                return
            }
            if !discoveryEnabled {
                connectionManager.send(message: .pairResponse(accepted: false, publicKey: "", reason: "Discovery is currently disabled on this Mac."), to: peer)
                statusMessage = "Rejected pairing request (Discovery Stopped)"
                return
            }
            if !isMultiplePairedDevicesEnabled, let paired = TrustStore.shared.getPairedDevice(), paired.deviceName != peerName && paired.deviceId != peerId {
                connectionManager.send(message: .pairResponse(accepted: false, publicKey: "", reason: "Mac is already paired with '\(paired.deviceName)'. Unpair first or enable Multiple Paired Devices in Settings."), to: peer)
                statusMessage = "Rejected pairing from \(peerName) (already paired with \(paired.deviceName))"
                return
            }
            pairingManager.initiatePairing(peerId: peerId, peerName: peerName, peerKeyBase64: publicKey)
            var pin = ""
            if case .waitingForPin(let p) = pairingManager.state {
                pin = p
                pairingPin = p
            }
            peer.isPairing = true
            connectionManager.makePrimary(peer)
            incomingPairingRequest = PairingRequestInfo(peerName: peerName, publicKey: publicKey, pin: pin, peerSessionId: peer.id)
            statusMessage = "Pairing request from \(peerName) • Awaiting approval"
            let content = UNMutableNotificationContent()
            content.title = "DexoLink: Pairing Request"
            content.body = "\(peerName) wants to pair with your Mac. Code \(pin). Accept connection?"
            content.sound = .default
            content.categoryIdentifier = "PAIRING_CATEGORY"
            UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "dexolink_pairing_\(peerName)", content: content, trigger: nil), withCompletionHandler: nil)

        case let .pairResponse(accepted, publicKey, reason):
            let peerName = peer.deviceName.isEmpty ? "Device" : peer.deviceName
            let peerId = peer.deviceId
            guard peer.pairRequestSent else {
                print("Ignoring a pairing answer from \(peer.address): this Mac never asked")
                return
            }
            peer.pairRequestSent = false
            peer.isPairing = false
            if accepted {
                pairingManager.initiatePairing(peerId: peerId, peerName: peerName, peerKeyBase64: publicKey)
                pairingManager.confirmPairing()
                TrustStore.shared.updateFingerprint(deviceId: peerId, fingerprint: peer.fingerprint)
                connectionManager.markAuthenticated(peer)
                connectionManager.settleDuplicates(of: peer)
                pairingPin = nil
                applyClipboardSyncDirection()
                statusMessage = "Connected to \(peerName) (Paired)"
                if !isMultiplePairedDevicesEnabled {
                    discoveryService.stopBrowsing()
                    isActivelyScanning = false
                }
            } else {
                let msg = reason ?? "Pairing declined by \(peerName)"
                statusMessage = msg
                heldDeviceIds.insert(peerId)
                connectionManager.disconnect(peer: peer, reason: "pairing declined")
                if discoveryEnabled {
                    discoveryService.startBrowsing()
                    isActivelyScanning = true
                    statusMessage = "Pairing rejected: \(msg). Continuing discovery..."
                }
            }
            refreshPeers()

        case .unpair:
            let name = peer.deviceName.isEmpty ? "Device" : peer.deviceName
            print("\(name) requested unpair")
            TrustStore.shared.unpairDevice(deviceId: peer.deviceId)
            transferManager.failTransfers(for: peer)
            connectionManager.disconnect(peer: peer, reason: "unpaired")
            statusMessage = "\(name) unpaired"
            refreshPeers()

        case .ping, .pong:
            if case .pong = message, let latency = peer.latencyMs {
                lastPingLatencyMs = latency
                if pingStartTime != nil {
                    statusMessage = "Ping reply from \(peer.deviceName): \(latency)ms"
                    pingStartTime = nil
                }
            }

        case let .error(code, text):
            // A stranger that dialled us doesn't get to put text on the screen.
            guard peer.isAuthenticated || !peer.isIncoming else { return }
            statusMessage = "\(peer.deviceName.isEmpty ? "Peer" : peer.deviceName): \(text.prefix(200))"
            print("Peer error [\(code)]: \(text)")

        case let .clipboardMode(mode):
            switch mode {
            case "android_to_mac":
                clipboardManager.direction = .receiveOnly
                statusMessage = "Mode: Android → Mac (Receive Only)"
            case "mac_to_android":
                clipboardManager.direction = .sendOnly
                statusMessage = "Mode: Mac → Android (Send Only)"
            default:
                clipboardManager.direction = isClipboardSyncEnabled ? .bidirectional : .disabled
                statusMessage = "Mode: Two-Way Sync Active"
            }

        case .clipboardPush, .clipboardAck, .clipboardImageMeta, .clipboardImageChunk, .clipboardImageComplete:
            clipboardManager.handleMessage(message)
            if case let .clipboardPush(seq, content, id, hash, origin, ts) = message, isMultiplePairedDevicesEnabled {
                for other in connectedPeers where other.isAuthenticated && other.id != peer.id {
                    if let p = connectionManager.peer(withId: other.id) {
                        connectionManager.send(message: .clipboardPush(sequenceNumber: seq, content: content, id: id, hash: hash, originDeviceId: origin, timestamp: ts), to: p)
                    }
                }
            }

        case let .deviceNotification(id, appName, title, text, _, _, _):
            connectionManager.send(message: .deviceNotificationAck(id: id), to: peer)
            guard isDeviceNotificationsEnabled else { return }
            let content = UNMutableNotificationContent()
            content.title = connectedPeers.filter({ $0.isAuthenticated }).count > 1 ? "\(appName) • \(peer.deviceName)" : appName
            if !title.isEmpty && title != appName { content.subtitle = title }
            content.body = text
            content.sound = .default
            UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "device_notif_\(id)", content: content, trigger: nil))

        case let .deviceNotificationDismiss(id):
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ["device_notif_\(id)"])

        case .deviceNotificationAck:
            break

        case .continuityActivity, .continuityAck, .continuityDismiss, .continuityState:
            continuityManager.handleMessage(message)

        case let .streamResponse(streamId, streamType, accepted, reason):
            if accepted {
                if streamType == "camera" {
                    CameraStreamWindowController.shared.showStream(streamId: streamId, deviceName: peer.deviceName)
                    statusMessage = "Streaming camera from \(peer.deviceName)"
                } else if streamType == "screen" || streamType == "desktop_mode" {
                    ScreenStreamWindowController.shared.showStream(streamId: streamId, deviceName: peer.deviceName)
                    statusMessage = "Screen mirroring with \(peer.deviceName)"
                }
            } else {
                statusMessage = "\(streamType.capitalized) stream rejected: \(reason ?? "unknown error")"
                streamManager.stopStream(streamId: streamId, notifyViewer: false)
                if streamType == "camera" {
                    CameraStreamWindowController.shared.close()
                } else {
                    ScreenStreamWindowController.shared.showError(reason ?? "\(peer.deviceName) declined screen sharing")
                }
            }

        case let .streamRequest(streamId, streamType, options):
            if options?["action"] == "switch_camera" { return }
            if let resp = streamManager.handleIncomingStreamRequest(streamId: streamId, streamType: streamType, options: options, from: peer) {
                connectionManager.send(message: resp, to: peer)
                if case let .streamResponse(_, _, accepted, _) = resp, accepted, options?["direction"] == "outgoing", options?["action"] != "request_stream" {
                    if streamType == "camera" {
                        VirtualCameraWriter.shared.setLive(true)
                        CameraStreamWindowController.shared.showStream(streamId: streamId, deviceName: peer.deviceName)
                    } else {
                        ScreenStreamWindowController.shared.showStream(streamId: streamId, deviceName: peer.deviceName)
                    }
                }
            }

        case let .desktopInputEvent(streamId, eventType, x, y, button, key, modifiers, dx, dy, text):
            streamManager.handleDesktopInput(streamId: streamId, eventType: eventType, x: x, y: y, button: button, key: key, modifiers: modifiers, dx: dx, dy: dy, text: text, from: peer)

        case .disconnect:
            guard peer.isAuthenticated else {
                connectionManager.disconnect(peer: peer, reason: "closed by peer")
                return
            }
            let name = peer.deviceName.isEmpty ? "The phone" : peer.deviceName
            heldDeviceIds.insert(peer.deviceId)
            streamManager.stopStreams(for: peer)
            connectionManager.disconnect(peer: peer, reason: "closed by \(name)")
            connectedPeers.removeAll { $0.id == peer.id }
            if connectedPeers.isEmpty {
                connectionState = .disconnected
                clipboardManager.direction = .disabled
            }
            statusMessage = "\(name) disconnected"

        case let .streamStop(streamId, _):
            let type = streamManager.getStreamType(streamId: streamId)
            streamManager.stopStream(streamId: streamId, notifyViewer: false)
            if type == .camera {
                CameraStreamWindowController.shared.close()
                VirtualCameraWriter.shared.setLive(false)
            } else if type != nil {
                ScreenStreamWindowController.shared.close()
            }

        case let .webrtcSignal(streamId, streamType, signalType, sdp, candidate, sdpMid, sdpMLineIndex, options):
            WebRtcSignalingManager.shared.handleIncomingSignal(streamId: streamId, streamType: streamType, signalType: signalType, sdp: sdp, candidate: candidate, sdpMid: sdpMid, sdpMLineIndex: sdpMLineIndex, options: options, connectionManager: connectionManager)

        default:
            transferManager.handleMessage(message, from: peer)
        }
    }
}

extension AppState: ClipboardManagerDelegate {
    func clipboardManager(_ manager: ClipboardManager, didReceiveText text: String) {
        DispatchQueue.main.async {
            self.lastSyncedClipboardSnippet = text
            self.statusMessage = "Synced from \(self.connectedDeviceName ?? "Android")"
            self.clipboardHistory = manager.history
            print("Auto-synced clipboard from Android (\(text.count) chars)")

            // Deliver notification banner so the user knows text is ready on MacBook
            self.showClipboardNotification(text: text)

            if self.isAutoTypeIncomingEnabled && KeystrokeTyper.isTrusted {
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) { KeystrokeTyper.type(text) }
            } else if self.isAutoPasteAtCursorEnabled {
                self.simulatePasteKeystroke()
            }
        }
    }

    func clipboardManager(_ manager: ClipboardManager, didSendText text: String) {
        DispatchQueue.main.async {
            self.lastSyncedClipboardSnippet = text
            self.statusMessage = "Synced to \(self.connectedDeviceName ?? "Android")"
            self.clipboardHistory = manager.history
            print("Auto-synced clipboard to Android (\(text.count) chars)")
        }
    }

    func clipboardManagerDidUpdateHistory(_ manager: ClipboardManager) {
        DispatchQueue.main.async {
            self.clipboardHistory = manager.history
        }
    }
}

extension AppState: TransferManagerDelegate {
    func transferManager(_ manager: TransferManager, didUpdateItem item: TransferItem) {
        DispatchQueue.main.async {
            switch item.state {
            case .pending, .transferring, .paused, .verifying:
                self.activeTransfer = item
            case .completed, .failed, .cancelled:
                self.activeTransfer = nil
                self.recentTransfers = manager.completedTransfers
            }
        }
    }

    func transferManager(_ manager: TransferManager, didCompleteItem item: TransferItem) {
        DispatchQueue.main.async {
            self.activeTransfer = nil
            self.recentTransfers = manager.completedTransfers
            self.statusMessage = item.isOutgoing ? "Sent: \(item.name)" : "Received: \(item.name)"
            self.showFileTransferNotification(item: item)
        }
    }

    func showFileTransferNotification(item: TransferItem) {
        let isOutgoing = item.isOutgoing
        let title = isOutgoing ? "File Sent" : "File Received"
        let peer = self.connectedDeviceName ?? "Connected Device"
        let formattedSize = ByteCountFormatter.string(fromByteCount: item.size, countStyle: .file)
        let body = isOutgoing ? "Successfully sent \(item.name) (\(formattedSize)) to \(peer)" : "Received \(item.name) (\(formattedSize)) • Saved to Downloads/DexoLink"

        let content = UNMutableNotificationContent()
        content.title = title
        content.subtitle = item.name
        content.body = body
        content.sound = .default
        content.categoryIdentifier = "FILE_TRANSFER_CATEGORY"

        // Determine local file URL
        let fileURL: URL? = {
            if let local = item.localURL, FileManager.default.fileExists(atPath: local.path) {
                return local
            }
            let downloadCandidate = self.transferManager.downloadDirectory.appendingPathComponent(item.name)
            if FileManager.default.fileExists(atPath: downloadCandidate.path) {
                return downloadCandidate
            }
            return nil
        }()

        if let fileURL = fileURL {
            content.userInfo = ["filePath": fileURL.path]

            // If it is an image, video, or audio file, attach UNNotificationAttachment
            let ext = fileURL.pathExtension.lowercased()
            let supportedMediaExtensions = ["jpg", "jpeg", "png", "webp", "gif", "heic", "tiff", "bmp", "mp4", "mov", "m4v", "mp3", "m4a", "wav"]
            if supportedMediaExtensions.contains(ext) {
                if let attachment = try? UNNotificationAttachment(identifier: "preview_\(item.id)", url: fileURL, options: nil) {
                    content.attachments = [attachment]
                }
            }
        }

        let request = UNNotificationRequest(identifier: "dexolink_transfer_\(item.id)", content: content, trigger: nil)
        UNUserNotificationCenter.current().add(request) { error in
            if let error = error {
                print("[FileTransfer] Failed to display notification: \(error.localizedDescription)")
            } else {
                print("[FileTransfer] Delivered notification with preview for \(item.name)")
            }
        }
    }

    func transferManager(_ manager: TransferManager, didFailItem item: TransferItem, error: String) {
        DispatchQueue.main.async {
            self.activeTransfer = nil
            self.recentTransfers = manager.completedTransfers
            self.statusMessage = "Transfer failed: \(error)"
        }
    }
}

/// Lets files be dropped straight onto the menu bar icon.
final class StatusItemDropTarget: NSObject, NSWindowDelegate, NSDraggingDestination {
    var onEnter: (() -> Void)?
    var onDrop: (([URL]) -> Void)?

    func draggingEntered(_ sender: NSDraggingInfo) -> NSDragOperation {
        onEnter?()
        return .copy
    }

    func draggingUpdated(_ sender: NSDraggingInfo) -> NSDragOperation { .copy }

    func performDragOperation(_ sender: NSDraggingInfo) -> Bool {
        let urls = sender.draggingPasteboard.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL] ?? []
        guard !urls.isEmpty else { return false }
        onDrop?(urls)
        return true
    }
}
