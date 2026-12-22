import CoreBluetooth
import Foundation
@preconcurrency import NordicDFU
import R2CAppleRadios

/// Legacy Nordic DFU (Adafruit nRF52 bootloader 0.4.4) for one board already in update mode.
/// `forceDfu` keeps the library from looking for a buttonless service: the board is already AdaDFU.
final class BtrxNordicOtaTransfer: NSObject, BtrxOtaImageTransfer, DFUServiceDelegate, DFUProgressDelegate, LoggerDelegate {
    static func install() {
        BtrxOtaSession.transferFactory = { BtrxNordicOtaTransfer() }
    }

    private var controller: DFUServiceController?
    private var onProgress: ((Int) -> Void)?
    private var onLog: ((String) -> Void)?
    private var onDone: ((String?) -> Void)?
    private var finished = false

    func transfer(peripheral: CBPeripheral, firmwareURL: URL, progress: @escaping (Int) -> Void, log: @escaping (String) -> Void, completion: @escaping (String?) -> Void) {
        onProgress = progress
        onLog = log
        onDone = completion
        finished = false
        let firmware: DFUFirmware
        do {
            firmware = try DFUFirmware(urlToZipFile: firmwareURL)
        } catch {
            completion(error.localizedDescription)
            return
        }
        let initiator = DFUServiceInitiator().with(firmware: firmware)
        initiator.delegate = self
        initiator.progressDelegate = self
        initiator.logger = self
        initiator.forceDfu = true
        // PRN 8 (<= 10): the Adafruit UF2 bootloader's legacy DFU rejects faster bursts with Status 6 OPERATION FAILED.
        initiator.packetReceiptNotificationParameter = 8
        initiator.alternativeAdvertisingNameEnabled = false
        controller = initiator.start(target: peripheral)
        if controller == nil { finish("Could not start the firmware transfer.") }
    }

    func abort() { controller?.abort() }

    func dfuProgressDidChange(for part: Int, outOf totalParts: Int, to progress: Int,
                              currentSpeedBytesPerSecond: Double, avgSpeedBytesPerSecond: Double) {
        onProgress?(progress)
    }

    func dfuStateDidChange(to state: DFUState) {
        if state == .completed { finish(nil) }
    }

    func dfuError(_ error: DFUError, didOccurWithMessage message: String) {
        finish(message.isEmpty ? "\(error)" : message)
    }

    func logWith(_ level: LogLevel, message: String) { onLog?(message) }

    private func finish(_ error: String?) {
        guard !finished else { return }
        finished = true
        onDone?(error)
        onDone = nil
    }
}
