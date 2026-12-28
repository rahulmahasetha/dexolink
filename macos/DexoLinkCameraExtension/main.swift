import Foundation
import CoreMediaIO

let providerSource = DexoProviderSource(clientQueue: nil)
CMIOExtensionProvider.startService(provider: providerSource.provider)
CFRunLoopRun()
