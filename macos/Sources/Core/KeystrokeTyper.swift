import Foundation
#if os(macOS)
import AppKit
import Carbon.HIToolbox

public enum KeystrokeTyper {
    public static let modShift = 1
    public static let modControl = 2
    public static let modOption = 4
    public static let modCommand = 8

    public static var isTrusted: Bool { AXIsProcessTrusted() }

    public static func requestAccess() {
        let options: NSDictionary = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true]
        AXIsProcessTrustedWithOptions(options)
    }

    @discardableResult
    public static func type(_ text: String, delayPerChunkMs: UInt32 = 2) -> Bool {
        guard isTrusted, !text.isEmpty else { return false }
        let source = CGEventSource(stateID: .combinedSessionState)
        var pending: [UniChar] = []
        func flush() {
            guard !pending.isEmpty else { return }
            if let down = CGEvent(keyboardEventSource: source, virtualKey: 0, keyDown: true),
               let up = CGEvent(keyboardEventSource: source, virtualKey: 0, keyDown: false) {
                pending.withUnsafeBufferPointer { ptr in
                    down.keyboardSetUnicodeString(stringLength: ptr.count, unicodeString: ptr.baseAddress)
                    up.keyboardSetUnicodeString(stringLength: ptr.count, unicodeString: ptr.baseAddress)
                }
                down.post(tap: .cghidEventTap)
                up.post(tap: .cghidEventTap)
            }
            pending.removeAll()
            if delayPerChunkMs > 0 { usleep(delayPerChunkMs * 1000) }
        }
        for scalar in text.unicodeScalars {
            if scalar == "\n" || scalar == "\r" {
                flush()
                pressKey(code: CGKeyCode(kVK_Return), modifiers: 0)
                continue
            }
            if scalar == "\t" {
                flush()
                pressKey(code: CGKeyCode(kVK_Tab), modifiers: 0)
                continue
            }
            pending.append(contentsOf: Array(String(scalar).utf16))
            if pending.count >= 16 { flush() }
        }
        flush()
        return true
    }

    public static func pressKey(code: CGKeyCode, modifiers: Int) {
        let source = CGEventSource(stateID: .combinedSessionState)
        let flags = cgFlags(modifiers)
        guard let down = CGEvent(keyboardEventSource: source, virtualKey: code, keyDown: true),
              let up = CGEvent(keyboardEventSource: source, virtualKey: code, keyDown: false) else { return }
        down.flags = flags
        up.flags = flags
        down.post(tap: .cghidEventTap)
        up.post(tap: .cghidEventTap)
    }

    public static func keyEvent(code: CGKeyCode, modifiers: Int, down: Bool) {
        let source = CGEventSource(stateID: .combinedSessionState)
        guard let event = CGEvent(keyboardEventSource: source, virtualKey: code, keyDown: down) else { return }
        event.flags = cgFlags(modifiers)
        event.post(tap: .cghidEventTap)
    }

    public static func pressKey(named name: String, modifiers: Int) -> Bool {
        if let code = keyCode(for: name) {
            pressKey(code: code, modifiers: modifiers)
            return true
        }
        if name.count == 1, modifiers == 0 {
            return type(name)
        }
        if name.count == 1, let code = keyCode(forCharacter: name) {
            pressKey(code: code, modifiers: modifiers)
            return true
        }
        return false
    }

    public static func cgFlags(_ modifiers: Int) -> CGEventFlags {
        var flags: CGEventFlags = []
        if modifiers & modShift != 0 { flags.insert(.maskShift) }
        if modifiers & modControl != 0 { flags.insert(.maskControl) }
        if modifiers & modOption != 0 { flags.insert(.maskAlternate) }
        if modifiers & modCommand != 0 { flags.insert(.maskCommand) }
        return flags
    }

    public static func keyCode(for name: String) -> CGKeyCode? {
        let map: [String: Int] = [
            "return": kVK_Return, "enter": kVK_Return, "tab": kVK_Tab, "space": kVK_Space,
            "backspace": kVK_Delete, "delete": kVK_ForwardDelete, "escape": kVK_Escape, "esc": kVK_Escape,
            "up": kVK_UpArrow, "arrow_up": kVK_UpArrow, "down": kVK_DownArrow, "arrow_down": kVK_DownArrow,
            "left": kVK_LeftArrow, "arrow_left": kVK_LeftArrow, "right": kVK_RightArrow, "arrow_right": kVK_RightArrow,
            "home": kVK_Home, "end": kVK_End, "pageup": kVK_PageUp, "pagedown": kVK_PageDown,
            "f1": kVK_F1, "f2": kVK_F2, "f3": kVK_F3, "f4": kVK_F4, "f5": kVK_F5, "f6": kVK_F6,
            "f7": kVK_F7, "f8": kVK_F8, "f9": kVK_F9, "f10": kVK_F10, "f11": kVK_F11, "f12": kVK_F12,
            "capslock": kVK_CapsLock, "shift": kVK_Shift, "control": kVK_Control, "ctrl": kVK_Control,
            "option": kVK_Option, "alt": kVK_Option, "command": kVK_Command, "cmd": kVK_Command,
            "volume_up": kVK_VolumeUp, "volume_down": kVK_VolumeDown, "mute": kVK_Mute
        ]
        if let code = map[name.lowercased()] { return CGKeyCode(code) }
        return nil
    }

    public static func keyCode(forCharacter ch: String) -> CGKeyCode? {
        let map: [String: Int] = [
            "a": kVK_ANSI_A, "b": kVK_ANSI_B, "c": kVK_ANSI_C, "d": kVK_ANSI_D, "e": kVK_ANSI_E, "f": kVK_ANSI_F,
            "g": kVK_ANSI_G, "h": kVK_ANSI_H, "i": kVK_ANSI_I, "j": kVK_ANSI_J, "k": kVK_ANSI_K, "l": kVK_ANSI_L,
            "m": kVK_ANSI_M, "n": kVK_ANSI_N, "o": kVK_ANSI_O, "p": kVK_ANSI_P, "q": kVK_ANSI_Q, "r": kVK_ANSI_R,
            "s": kVK_ANSI_S, "t": kVK_ANSI_T, "u": kVK_ANSI_U, "v": kVK_ANSI_V, "w": kVK_ANSI_W, "x": kVK_ANSI_X,
            "y": kVK_ANSI_Y, "z": kVK_ANSI_Z,
            "0": kVK_ANSI_0, "1": kVK_ANSI_1, "2": kVK_ANSI_2, "3": kVK_ANSI_3, "4": kVK_ANSI_4,
            "5": kVK_ANSI_5, "6": kVK_ANSI_6, "7": kVK_ANSI_7, "8": kVK_ANSI_8, "9": kVK_ANSI_9,
            "-": kVK_ANSI_Minus, "=": kVK_ANSI_Equal, "[": kVK_ANSI_LeftBracket, "]": kVK_ANSI_RightBracket,
            "\\": kVK_ANSI_Backslash, ";": kVK_ANSI_Semicolon, "'": kVK_ANSI_Quote, ",": kVK_ANSI_Comma,
            ".": kVK_ANSI_Period, "/": kVK_ANSI_Slash, "`": kVK_ANSI_Grave, " ": kVK_Space
        ]
        if let code = map[ch.lowercased()] { return CGKeyCode(code) }
        return nil
    }

    public static func pasteClipboardAtCursor() {
        pressKey(code: CGKeyCode(kVK_ANSI_V), modifiers: modCommand)
    }

    public static func typeClipboardAtCursor() -> Bool {
        guard let text = NSPasteboard.general.string(forType: .string), !text.isEmpty else { return false }
        return type(text)
    }
}
#endif
