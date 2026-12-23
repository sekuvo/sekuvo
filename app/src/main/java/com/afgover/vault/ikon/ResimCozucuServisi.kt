package com.afgover.vault.ikon

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Kullanıcının seçtiği resmi **yalıtılmış bir süreçte** çözer
 * (manifest: `android:isolatedProcess="true"`, süreç `:resim`).
 *
 * Neden: resim çözücüler (JPEG, PNG, WebP, HEIF…) yerel koddur ve özel
 * hazırlanmış bir dosyayla tetiklenen açıkları olmuştur (2023, libwebp).
 * Kasa açıkken ana süreçte veri anahtarı bellektedir; çözücü orada çalışsaydı
 * böyle bir açık anahtara uzanabilirdi. Bu süreç ise sistemin verdiği
 * rastgele bir kullanıcı kimliğiyle, hiçbir izin olmadan çalışır: uygulamanın
 * dosyalarına, veritabanına, Keystore'a ve ağa erişemez. Elindeki tek şey
 * borudan verilen baytlardır, geri verdiği tek şey ham piksellerdir. Ana
 * süreç o pikselleri yalnız boyut denetimiyle alır, hiçbir biçim çözmez.
 *
 * Bu süreçte [com.afgover.vault.VaultApp.onCreate] hiçbir şey kurmaz.
 *
 * Protokol (tek yönlü tek çağrı, [KOD_COZ]): iki dosya tanıtıcısı gelir,
 * giriş borusu (resmin baytları) ve çıkış borusu. Çıkışa yazılan: durum,
 * sonra durum [DURUM_TAMAM] ise genişlik, yükseklik ve satır satır ARGB;
 * hepsi büyük uçlu 32 bit tamsayı.
 */
class ResimCozucuServisi : Service() {

    override fun onBind(intent: Intent): IBinder = Baglayici()

    private class Baglayici : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != KOD_COZ) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(TANIM)
            val giris = data.readFileDescriptor()
            val cikis = data.readFileDescriptor()
            if (giris == null || cikis == null) {
                giris?.close()
                cikis?.close()
                return true
            }
            // Çağrı tek yönlü: bağlayıcı iş parçacığı çözme süresince tutulmaz.
            Thread({ ResimCozme.coz(giris, cikis) }, "resim-coz").start()
            return true
        }
    }

    companion object {
        const val TANIM = "com.afgover.vault.ikon.ResimCozucu"
        const val KOD_COZ = IBinder.FIRST_CALL_TRANSACTION

        const val DURUM_TAMAM = 0
        const val DURUM_COZULEMEDI = 1
        const val DURUM_BUYUK = 2

        /** Kabul edilen en büyük dosya: telefon fotoğraflarının çok üstü. */
        const val MAX_GIRIS = 40 * 1024 * 1024

        /** Ana sürece dönen resmin uzun kenarı: kırpma için bol, belleğe hafif. */
        const val MAX_KENAR = 1024
    }
}

/** Yalnız yalıtılmış süreçte çalışan çözme işi. */
internal object ResimCozme {

    /** Çözülmeye kalkışılmayacak kadar büyük boyut (piksel sayısı). */
    private const val MAX_PIKSEL = 400_000_000L

    private class CokBuyuk : IOException()

    fun coz(giris: ParcelFileDescriptor, cikis: ParcelFileDescriptor) {
        val durumVeResim: Pair<Int, Bitmap?> = try {
            val baytlar = ParcelFileDescriptor.AutoCloseInputStream(giris).use { oku(it) }
            val bmp = bitmap(baytlar)
            if (bmp == null) ResimCozucuServisi.DURUM_COZULEMEDI to null else ResimCozucuServisi.DURUM_TAMAM to bmp
        } catch (e: CokBuyuk) {
            ResimCozucuServisi.DURUM_BUYUK to null
        } catch (e: Throwable) {
            // Bozuk dosya, desteklenmeyen biçim ya da bellek yetmezliği.
            ResimCozucuServisi.DURUM_COZULEMEDI to null
        }
        try {
            DataOutputStream(BufferedOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(cikis), 64 * 1024)).use { out ->
                out.writeInt(durumVeResim.first)
                val bmp = durumVeResim.second ?: return
                val w = bmp.width
                val h = bmp.height
                out.writeInt(w)
                out.writeInt(h)
                val satir = IntArray(w)
                val tampon = ByteBuffer.allocate(w * 4)
                for (y in 0 until h) {
                    bmp.getPixels(satir, 0, w, 0, y, w, 1)
                    tampon.clear()
                    tampon.asIntBuffer().put(satir)
                    out.write(tampon.array(), 0, w * 4)
                }
            }
        } catch (_: IOException) {
            // Ana süreç vazgeçip boruyu kapattı.
        }
    }

    private fun oku(girdi: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val tampon = ByteArray(64 * 1024)
        while (true) {
            val n = girdi.read(tampon)
            if (n < 0) break
            out.write(tampon, 0, n)
            if (out.size() > ResimCozucuServisi.MAX_GIRIS) throw CokBuyuk()
        }
        return out.toByteArray()
    }

    /** Baytları çözer, EXIF yönünü uygular, uzun kenarı [ResimCozucuServisi.MAX_KENAR]'a indirir. */
    private fun bitmap(b: ByteArray): Bitmap? {
        if (b.isEmpty()) return null
        var bmp = (if (Build.VERSION.SDK_INT >= 28) yeniCozucu(b) else eskiCozucu(b)) ?: return null
        val uzun = max(bmp.width, bmp.height)
        if (uzun > ResimCozucuServisi.MAX_KENAR) {
            val oran = ResimCozucuServisi.MAX_KENAR.toFloat() / uzun
            bmp = Bitmap.createScaledBitmap(
                bmp,
                max(1, (bmp.width * oran).roundToInt()),
                max(1, (bmp.height * oran).roundToInt()),
                true
            )
        }
        if (bmp.config != Bitmap.Config.ARGB_8888) bmp = bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        return bmp
    }

    /** Uzun kenarı hedefin altına düşürmeyen en büyük ikinin kuvveti. */
    private fun ornekleme(w: Int, h: Int): Int {
        var s = 1
        while (max(w, h) / (s * 2) >= ResimCozucuServisi.MAX_KENAR) s *= 2
        return s
    }

    /** API 28+: EXIF yönünü ImageDecoder kendisi uygular. */
    @RequiresApi(28)
    private fun yeniCozucu(b: ByteArray): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(b))) { cozucu, bilgi, _ ->
            val w = bilgi.size.width
            val h = bilgi.size.height
            if (w <= 0 || h <= 0 || w.toLong() * h > MAX_PIKSEL) throw IOException("boyut")
            cozucu.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            cozucu.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            cozucu.setTargetSampleSize(ornekleme(w, h))
        }

    /** API 26–27: BitmapFactory, yön EXIF'ten elle. */
    private fun eskiCozucu(b: ByteArray): Bitmap? {
        val sinir = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, sinir)
        val w = sinir.outWidth
        val h = sinir.outHeight
        if (w <= 0 || h <= 0 || w.toLong() * h > MAX_PIKSEL) return null
        val ayar = BitmapFactory.Options().apply {
            inSampleSize = ornekleme(w, h)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeByteArray(b, 0, b.size, ayar) ?: return null
        val yon = try {
            ExifInterface(ByteArrayInputStream(b)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val m = Matrix()
        when (yon) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.setRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(270f)
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }
}
