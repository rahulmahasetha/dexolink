import Foundation
#if os(macOS)
import AppKit
import Vision

public enum ScreenTextRecognizer {
    public enum RecognizerError: Error {
        case cancelled
        case captureFailed
        case noText
    }

    public static func captureRegionAndRecognize(completion: @escaping (Result<String, Error>) -> Void) {
        let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("dexolink_ocr_\(UUID().uuidString).png")
        DispatchQueue.global(qos: .userInitiated).async {
            let task = Process()
            task.executableURL = URL(fileURLWithPath: "/usr/sbin/screencapture")
            task.arguments = ["-i", "-x", "-t", "png", tmp.path]
            do {
                try task.run()
                task.waitUntilExit()
            } catch {
                DispatchQueue.main.async { completion(.failure(error)) }
                return
            }
            guard FileManager.default.fileExists(atPath: tmp.path), let image = NSImage(contentsOf: tmp) else {
                DispatchQueue.main.async { completion(.failure(RecognizerError.cancelled)) }
                return
            }
            defer { try? FileManager.default.removeItem(at: tmp) }
            recognize(image: image) { result in
                DispatchQueue.main.async { completion(result) }
            }
        }
    }

    public static func recognize(image: NSImage, completion: @escaping (Result<String, Error>) -> Void) {
        guard let cgImage = image.cgImage(forProposedRect: nil, context: nil, hints: nil) else {
            completion(.failure(RecognizerError.captureFailed))
            return
        }
        let request = VNRecognizeTextRequest { request, error in
            if let error = error {
                completion(.failure(error))
                return
            }
            let observations = (request.results as? [VNRecognizedTextObservation]) ?? []
            let lines = observations
                .sorted { a, b in
                    if abs(a.boundingBox.minY - b.boundingBox.minY) > 0.01 { return a.boundingBox.minY > b.boundingBox.minY }
                    return a.boundingBox.minX < b.boundingBox.minX
                }
                .compactMap { $0.topCandidates(1).first?.string }
            let text = lines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
            if text.isEmpty {
                completion(.failure(RecognizerError.noText))
            } else {
                completion(.success(text))
            }
        }
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = true
        if #available(macOS 13.0, *) {
            request.automaticallyDetectsLanguage = true
        }
        let handler = VNImageRequestHandler(cgImage: cgImage, options: [:])
        DispatchQueue.global(qos: .userInitiated).async {
            do {
                try handler.perform([request])
            } catch {
                completion(.failure(error))
            }
        }
    }

    public static func recognizeClipboardImage(completion: @escaping (Result<String, Error>) -> Void) {
        let pb = NSPasteboard.general
        guard let image = NSImage(pasteboard: pb) else {
            completion(.failure(RecognizerError.captureFailed))
            return
        }
        recognize(image: image) { result in
            DispatchQueue.main.async { completion(result) }
        }
    }
}
#endif
