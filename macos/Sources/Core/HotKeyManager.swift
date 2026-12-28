import Foundation
#if os(macOS)
import Carbon.HIToolbox

public final class HotKeyManager {
    public static let shared = HotKeyManager()

    private var handlers: [UInt32: () -> Void] = [:]
    private var refs: [UInt32: EventHotKeyRef] = [:]
    private var eventHandler: EventHandlerRef?
    private var nextId: UInt32 = 1

    private init() {
        var spec = EventTypeSpec(eventClass: OSType(kEventClassKeyboard), eventKind: UInt32(kEventHotKeyPressed))
        let callback: EventHandlerUPP = { _, event, userData in
            guard let event = event, let userData = userData else { return noErr }
            var hotKeyId = EventHotKeyID()
            GetEventParameter(event, EventParamName(kEventParamDirectObject), EventParamType(typeEventHotKeyID), nil, MemoryLayout<EventHotKeyID>.size, nil, &hotKeyId)
            let manager = Unmanaged<HotKeyManager>.fromOpaque(userData).takeUnretainedValue()
            manager.handlers[hotKeyId.id]?()
            return noErr
        }
        InstallEventHandler(GetApplicationEventTarget(), callback, 1, &spec, Unmanaged.passUnretained(self).toOpaque(), &eventHandler)
    }

    @discardableResult
    public func register(keyCode: Int, modifiers: Int, handler: @escaping () -> Void) -> UInt32 {
        let id = nextId
        nextId += 1
        var carbonMods: UInt32 = 0
        if modifiers & KeystrokeTyper.modShift != 0 { carbonMods |= UInt32(shiftKey) }
        if modifiers & KeystrokeTyper.modControl != 0 { carbonMods |= UInt32(controlKey) }
        if modifiers & KeystrokeTyper.modOption != 0 { carbonMods |= UInt32(optionKey) }
        if modifiers & KeystrokeTyper.modCommand != 0 { carbonMods |= UInt32(cmdKey) }
        var ref: EventHotKeyRef?
        let hotKeyId = EventHotKeyID(signature: OSType(0x4458_4F4C), id: id)
        let status = RegisterEventHotKey(UInt32(keyCode), carbonMods, hotKeyId, GetApplicationEventTarget(), 0, &ref)
        if status == noErr, let ref = ref {
            refs[id] = ref
            handlers[id] = handler
        }
        return id
    }

    public func unregister(_ id: UInt32) {
        if let ref = refs.removeValue(forKey: id) {
            UnregisterEventHotKey(ref)
        }
        handlers.removeValue(forKey: id)
    }
}
#endif
