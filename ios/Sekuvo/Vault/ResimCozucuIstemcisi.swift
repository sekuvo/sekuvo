import CoreTransferable
import ExtensionFoundation
import Foundation
import SekuvoCore
import UniformTypeIdentifiers
import XPC

/// Resimden ikon eklerken olabilecekler (Android `ResimCozucu.Sonuc`).
enum ResimHatasi: Error {
    /// Bozuk, desteklenmeyen ya da çözücü süreç cevap vermedi.
    case acilamadi
    /// `HamResim.maxGiris`'ten büyük dosya.
    case cokBuyuk
}

/// Fotoğraf seçiciden gelen dosyanın baytları. Dosya ana süreçte yalnız
/// okunur, çözülmez; sınırdan büyüğü sonuna kadar okunmaz (`veri` nil).
struct SecilenResim: Transferable {
    /// nil: dosya `HamResim.maxGiris`'ten büyük.
    let veri: Data?

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { gelen in
            let dosya = try FileHandle(forReadingFrom: gelen.file)
            defer { try? dosya.close() }
            let veri = try dosya.read(upToCount: HamResim.maxGiris + 1) ?? Data()
            return SecilenResim(veri: veri.count <= HamResim.maxGiris ? veri : nil)
        }
    }
}

/// Resim çözücü uzantının bağlandığı nokta: kullanıcı arayüzü yok, sıkı kum
/// havuzu. Kapsam varsayılan: yalnız bu uygulamanın içindeki uzantılar.
@available(iOS 26.0, *)
extension AppExtensionPoint {
    @Definition
    static var resimCozucu: AppExtensionPoint {
        Name("resim-cozucu")
        UserInterface(false)
        EnhancedSecurity()
    }
}

/// Seçilen resmi yardımcı uzantıya çözdürür (Android `ResimCozucu`). Her
/// resim için süreç açılır, cevaptan sonra kapanır; ana süreçte hiçbir resim
/// biçimi çözülmez, gelen pikseller `HamResim` ile denetlenir. Protokol
/// uzantı tarafında (`ResimCozucuUzantisi`) anlatılıyor.
@available(iOS 26.0, *)
enum ResimCozucuIstemcisi {

    /// Uzantının paket kimliği: noktaya başka bir uzantı bağlansa da yalnız bu kullanılır.
    static let uzantiKimligi = "com.sekuvo.app.resimcozucu"

    /// Çözme bundan uzun sürerse vazgeçilir (Android ile aynı).
    static let zamanAsimi: Duration = .seconds(30)

    static func coz(_ veri: Data) async throws -> HamResim {
        guard veri.count <= HamResim.maxGiris else { throw ResimHatasi.cokBuyuk }
        guard !veri.isEmpty else { throw ResimHatasi.acilamadi }
        let izleyici = try await AppExtensionPoint.Monitor(appExtensionPoint: .resimCozucu)
        guard let kimlik = izleyici.identities.first(where: { $0.bundleIdentifier == uzantiKimligi }) else {
            throw ResimHatasi.acilamadi
        }
        let surec = try await AppExtensionProcess(configuration: .init(appExtensionIdentity: kimlik))
        defer { surec.invalidate() }
        let oturum = Oturum(try surec.makeXPCSession())
        try oturum.xpc.activate()
        defer { oturum.xpc.cancel(reason: "bitti") }

        var istek = XPCDictionary()
        istek["resim"] = veri.withUnsafeBytes { xpc_data_create($0.baseAddress, $0.count) }
        // Süre dolunca oturum kapanır; bekleyen cevap hatayla döner.
        let bekci = Task {
            try await Task.sleep(for: zamanAsimi)
            oturum.xpc.cancel(reason: "zaman aşımı")
        }
        defer { bekci.cancel() }
        let cevap: Cevap = try await withCheckedThrowingContinuation { devam in
            oturum.xpc.send(message: istek) { sonuc in
                switch sonuc {
                case .success(let s): devam.resume(returning: Cevap(s))
                case .failure(let hata): devam.resume(throwing: hata)
                }
            }
        }
        switch cevap.durum {
        case 0:
            guard let w = cevap.genislik, let h = cevap.yukseklik, let piksel = cevap.piksel,
                  let resim = HamResim(genislik: w, yukseklik: h, rgba: piksel) else { throw ResimHatasi.acilamadi }
            return resim
        case 2:
            throw ResimHatasi.cokBuyuk
        default:
            throw ResimHatasi.acilamadi
        }
    }

    /// XPC oturumu iş parçacıkları arasında güvenle kullanılır (XPC nesneleri
    /// iş parçacığına bağlı değil); Swift'te `Sendable` işaretli olmadığı için kutu.
    private final class Oturum: @unchecked Sendable {
        let xpc: XPCSession
        init(_ xpc: XPCSession) { self.xpc = xpc }
    }

    /// Cevap, geldiği yerde ayrıştırılır: XPC nesnesi iş parçacığı geçmez.
    /// Piksel verisi beklenen boydan büyükse hiç kopyalanmaz.
    private struct Cevap: Sendable {
        let durum: Int64?
        let genislik: Int?
        let yukseklik: Int?
        let piksel: [UInt8]?

        init(_ s: XPCDictionary) {
            durum = s["durum"]
            let w: Int64? = s["genislik"], h: Int64? = s["yukseklik"]
            let sinir = Int64(HamResim.maxKenar)
            if let w, let h, (1...sinir).contains(w), (1...sinir).contains(h) {
                genislik = Int(w)
                yukseklik = Int(h)
            } else {
                genislik = nil
                yukseklik = nil
            }
            if let genislik, let yukseklik, let nesne = s["piksel", as: XPC_TYPE_DATA],
               xpc_data_get_length(nesne) == genislik * yukseklik * 4,
               let bas = xpc_data_get_bytes_ptr(nesne) {
                piksel = withExtendedLifetime(nesne) {
                    [UInt8](UnsafeRawBufferPointer(start: bas, count: genislik * yukseklik * 4))
                }
            } else {
                piksel = nil
            }
        }
    }
}
