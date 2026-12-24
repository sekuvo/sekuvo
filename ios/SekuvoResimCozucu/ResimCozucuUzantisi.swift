import CoreGraphics
import ExtensionFoundation
import Foundation
import ImageIO
import XPC

/// Sekuvo'nun resim çözücüsü (Android `ResimCozucuServisi` karşılığı).
///
/// Uygulamanın içinde gelen, ama ayrı bir süreçte ve Apple'ın "Enhanced
/// Security" kum havuzunda çalışan uzantı: kullanıcı arayüzü yok, sistem
/// hizmetlerinin çoğuna, uygulamanın dosyalarına, anahtar zincirine ve kasaya
/// erişemez. Resim çözücüler (JPEG, PNG, HEIF…) yerel koddur ve özel
/// hazırlanmış dosyalarla tetiklenen açıkları olmuştur; çözme burada olursa
/// böyle bir açık, kasa açıkken ana süreçteki veri anahtarına uzanamaz.
///
/// Protokol (XPC sözlüğü, tek istek tek cevap):
/// - istek: `resim` → dosyanın baytları (veri)
/// - cevap: `durum` → 0 tamam, 1 çözülemedi, 2 çok büyük; tamamsa ayrıca
///   `genislik`, `yukseklik` (tamsayı) ve `piksel` → satır satır RGBA,
///   sRGB, alfa önceden çarpılmış (veri).
/// Ana süreçteki karşılığı `ResimCozucuIstemcisi`; cevabı `HamResim` denetler.
@main
struct ResimCozucuUzantisi: AppExtension {

    @AppExtensionPoint.Bind
    var baglanti: AppExtensionPoint {
        AppExtensionPoint.Identifier(host: "com.sekuvo.app", name: "resim-cozucu")
    }

    var configuration: ConnectionHandler {
        ConnectionHandler(onSessionRequest: { istek in
            istek.accept(incomingMessageHandler: { (mesaj: XPCDictionary) -> XPCDictionary? in
                ResimCozme.cevap(mesaj)
            })
        })
    }
}

enum ResimCozme {

    static let durumTamam: Int64 = 0
    static let durumCozulemedi: Int64 = 1
    static let durumBuyuk: Int64 = 2

    /// Kabul edilen en büyük dosya (ana süreçteki `HamResim.maxGiris` ile aynı).
    static let maxGiris = 40 * 1024 * 1024

    /// Geri verilen resmin uzun kenarı (`HamResim.maxKenar` ile aynı).
    static let maxKenar = 1024

    /// Çözülmeye kalkışılmayacak kadar büyük boyut (piksel sayısı, Android ile aynı).
    static let maxPiksel = 400_000_000

    static func cevap(_ mesaj: XPCDictionary) -> XPCDictionary {
        var cevap = XPCDictionary()
        guard let nesne = mesaj["resim", as: XPC_TYPE_DATA] else {
            cevap["durum"] = durumCozulemedi
            return cevap
        }
        let boy = xpc_data_get_length(nesne)
        guard boy <= maxGiris else {
            cevap["durum"] = durumBuyuk
            return cevap
        }
        // Baytlar kopyalanır: sözlük ve XPC nesnesi bu çağrıdan sonra yaşamayabilir.
        guard boy > 0, let bas = xpc_data_get_bytes_ptr(nesne),
              let sonuc = coz(withExtendedLifetime(nesne) { Data(bytes: bas, count: boy) })
        else {
            cevap["durum"] = durumCozulemedi
            return cevap
        }
        cevap["durum"] = durumTamam
        cevap["genislik"] = Int64(sonuc.genislik)
        cevap["yukseklik"] = Int64(sonuc.yukseklik)
        cevap["piksel"] = sonuc.piksel.withUnsafeBytes { xpc_data_create($0.baseAddress, $0.count) }
        return cevap
    }

    /// Baytları çözer, EXIF yönünü uygular, uzun kenarı `maxKenar`'a indirir,
    /// sRGB'ye çizer. Bozuk, desteklenmeyen ya da aşırı büyük resimde nil.
    static func coz(_ veri: Data) -> (genislik: Int, yukseklik: Int, piksel: [UInt8])? {
        let kaynakSecenek = [kCGImageSourceShouldCache: false] as CFDictionary
        guard let kaynak = CGImageSourceCreateWithData(veri as CFData, kaynakSecenek),
              CGImageSourceGetCount(kaynak) > 0,
              let ozellik = CGImageSourceCopyPropertiesAtIndex(kaynak, 0, kaynakSecenek) as? [CFString: Any],
              let w = ozellik[kCGImagePropertyPixelWidth] as? Int,
              let h = ozellik[kCGImagePropertyPixelHeight] as? Int,
              w > 0, h > 0, w <= maxPiksel / h
        else { return nil }
        let secenek = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: maxKenar,
            kCGImageSourceShouldCacheImmediately: true,
        ] as CFDictionary
        guard let resim = CGImageSourceCreateThumbnailAtIndex(kaynak, 0, secenek),
              resim.width > 0, resim.height > 0 else { return nil }
        // Küçük resim sınırı aşmamalı; aşarsa burada indirilir.
        let oran = min(1, Double(maxKenar) / Double(max(resim.width, resim.height)))
        let gw = max(1, Int((Double(resim.width) * oran).rounded()))
        let gh = max(1, Int((Double(resim.height) * oran).rounded()))
        guard let renk = CGColorSpace(name: CGColorSpace.sRGB),
              let ctx = CGContext(data: nil, width: gw, height: gh, bitsPerComponent: 8, bytesPerRow: gw * 4,
                                  space: renk, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return nil }
        ctx.interpolationQuality = .high
        ctx.clear(CGRect(x: 0, y: 0, width: gw, height: gh))
        ctx.draw(resim, in: CGRect(x: 0, y: 0, width: gw, height: gh))
        guard let bellek = ctx.data else { return nil }
        let n = gw * gh * 4
        return (gw, gh, [UInt8](UnsafeBufferPointer(start: bellek.bindMemory(to: UInt8.self, capacity: n), count: n)))
    }
}
