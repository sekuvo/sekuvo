package com.afgover.vault.ikon

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Point
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Seçilen resmi ana süreçte hiç çözmeden, [ResimCozucuServisi]'nin yalıtılmış
 * sürecinde çözdürür ve ham pikselleri alır.
 *
 * Ana süreç dosyanın baytlarını yalnız taşır (sağlayıcıdan boruya). Dönen
 * pikseller boyut denetiminden geçer; hiçbir biçim ayrıştırılmaz. Her seçim
 * için yeni bir süreç açılır ve bağ koparılınca sistem onu sonlandırır:
 * çözülmüş resim o süreçle birlikte bellekten gider.
 */
object ResimCozucu {

    /** Ham resim: satır satır ARGB, uzun kenarı en çok [ResimCozucuServisi.MAX_KENAR]. */
    class HamResim(val genislik: Int, val yukseklik: Int, val argb: IntArray)

    sealed interface Sonuc {
        class Tamam(val resim: HamResim) : Sonuc
        data object Acilamadi : Sonuc
        data object CokBuyuk : Sonuc
    }

    /** Takılan bir çözücü (bozuk ya da düşman dosya) en geç bu sürede bırakılır. */
    private const val ZAMAN_ASIMI_MS = 30_000L

    /**
     * Çözümü sistemin donanım çözücüsüne (MediaCodec) dayanan biçimler.
     * Yalıtılmış süreç o servise ulaşamaz; çözücü orada çöker (ölçüldü,
     * Android 16 emülatörü). Ana uygulamayı etkilemez ama boşuna saniyeler
     * geçer, bu yüzden bunlar doğrudan küçük kopyayla açılır.
     */
    private val SISTEM_COZUCULU = setOf("image/heic", "image/heif", "image/heic-sequence", "image/heif-sequence")

    suspend fun coz(context: Context, uri: Uri): Sonuc {
        val app = context.applicationContext
        val (tur, boyut) = withContext(Dispatchers.IO) { tur(app, uri) to bildirilenBoyut(app, uri) }
        val ilk = when {
            // Bildirilen boy yalnız kestirme içindir; asıl sınır aktarırken sayılır.
            boyut != null && boyut > ResimCozucuServisi.MAX_GIRIS -> Sonuc.CokBuyuk
            tur in SISTEM_COZUCULU -> Sonuc.Acilamadi
            else -> dene(app) { app.contentResolver.openInputStream(uri) }
        }
        if (ilk is Sonuc.Tamam) return ilk
        // Galeri sağlayıcısının kendi ürettiği küçük kopya (uzun kenar en çok
        // 1024): HEIF, çok büyük dosya ya da başka bir nedenle açılamayan resim
        // için. Kopyayı sistem kendi sürecinde üretir (fotoğraf seçicinin
        // ızgarası da onu gösterir); burada o da yalıtılmış süreçte çözülür.
        val kucuk = dene(app) { kucukKopya(app, uri) }
        return if (kucuk is Sonuc.Tamam) kucuk else ilk
    }

    private fun tur(context: Context, uri: Uri): String? = try {
        context.contentResolver.getType(uri)?.lowercase()
    } catch (e: Exception) {
        null
    }

    private fun bildirilenBoyut(context: Context, uri: Uri): Long? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    } catch (e: Exception) {
        null
    }

    private fun kucukKopya(context: Context, uri: Uri): InputStream? {
        val ayar = Bundle().apply {
            putParcelable(ContentResolver.EXTRA_SIZE, Point(ResimCozucuServisi.MAX_KENAR, ResimCozucuServisi.MAX_KENAR))
        }
        // openTypedAssetFile API 29'da geldi (minSdk 26); Android 8-9'da
        // NoSuchMethodError verir ve o Exception değil, Error'dur: dene()'nin
        // yakalayıcısını aşıp uygulamayı düşürürdü. Aynı işi API 19'dan beri
        // openTypedAssetFileDescriptor yapar.
        return context.contentResolver.openTypedAssetFileDescriptor(uri, "image/*", ayar, null)?.createInputStream()
    }

    private suspend fun dene(app: Context, ac: () -> InputStream?): Sonuc {
        // Kaynak önce açılır: açılamıyorsa (ör. galeri küçük kopya üretemedi)
        // çözücü süreç hiç başlatılmaz. Sağlayıcı çağrısı engelleyicidir.
        val kaynak = withContext(Dispatchers.IO) {
            try {
                ac()
            } catch (e: Exception) {
                null
            }
        } ?: return Sonuc.Acilamadi
        val baglanti = Baglanti()
        val intent = Intent(app, ResimCozucuServisi::class.java)
        try {
            if (!app.bindService(intent, baglanti, Context.BIND_AUTO_CREATE)) return Sonuc.Acilamadi
            return withTimeoutOrNull(ZAMAN_ASIMI_MS) {
                val binder = baglanti.bekle() ?: return@withTimeoutOrNull Sonuc.Acilamadi
                val sonuc = CompletableDeferred<Sonuc>()
                // Borular engelleyici: ayrı iş parçacığı. Zaman aşımında bağ
                // kopar, süreç ölür, borular kapanır ve bu iş parçacığı da biter.
                Thread({
                    sonuc.complete(
                        try {
                            aktar(binder, kaynak)
                        } catch (e: Exception) {
                            Sonuc.Acilamadi
                        }
                    )
                }, "resim-aktar").start()
                sonuc.await()
            } ?: Sonuc.Acilamadi
        } finally {
            // bindService false dönse bile bağ bırakılmalı (belgelenmiş).
            try {
                app.unbindService(baglanti)
            } catch (_: IllegalArgumentException) {
            }
            try {
                kaynak.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun aktar(binder: IBinder, kaynak: InputStream): Sonuc {
        val giris = ParcelFileDescriptor.createPipe()
        val cikis = ParcelFileDescriptor.createPipe()
        ParcelFileDescriptor.AutoCloseInputStream(cikis[0]).use { okuma ->
            ParcelFileDescriptor.AutoCloseOutputStream(giris[1]).use { yazma ->
                val data = Parcel.obtain()
                try {
                    data.writeInterfaceToken(ResimCozucuServisi.TANIM)
                    data.writeFileDescriptor(giris[0].fileDescriptor)
                    data.writeFileDescriptor(cikis[1].fileDescriptor)
                    binder.transact(ResimCozucuServisi.KOD_COZ, data, null, IBinder.FLAG_ONEWAY)
                } finally {
                    data.recycle()
                    // Uçların kopyası artık öbür süreçte. Buradakiler kapanmazsa
                    // borunun sonu hiç gelmez.
                    giris[0].close()
                    cikis[1].close()
                }
                val sigdi = kopyala(kaynak, yazma, ResimCozucuServisi.MAX_GIRIS)
                if (!sigdi) return Sonuc.CokBuyuk
            }
            return oku(DataInputStream(BufferedInputStream(okuma, 64 * 1024)))
        }
    }

    /** [sinir]'dan fazlası gelirse durur ve false döner. */
    private fun kopyala(girdi: InputStream, cikti: OutputStream, sinir: Int): Boolean {
        val tampon = ByteArray(64 * 1024)
        var toplam = 0L
        while (true) {
            val n = girdi.read(tampon)
            if (n < 0) return true
            toplam += n
            if (toplam > sinir) return false
            cikti.write(tampon, 0, n)
        }
    }

    /** Yalıtılmış süreçten gelen yanıt: güvenilmez kabul edilir, yalnız boyutlar denetlenir. */
    private fun oku(girdi: DataInputStream): Sonuc {
        when (girdi.readInt()) {
            ResimCozucuServisi.DURUM_TAMAM -> Unit
            ResimCozucuServisi.DURUM_BUYUK -> return Sonuc.CokBuyuk
            else -> return Sonuc.Acilamadi
        }
        val w = girdi.readInt()
        val h = girdi.readInt()
        val sinir = 1..ResimCozucuServisi.MAX_KENAR
        if (w !in sinir || h !in sinir) return Sonuc.Acilamadi
        val satir = ByteArray(w * 4)
        val argb = IntArray(w * h)
        for (y in 0 until h) {
            girdi.readFully(satir)
            ByteBuffer.wrap(satir).asIntBuffer().get(argb, y * w, w)
        }
        return Sonuc.Tamam(HamResim(w, h, argb))
    }

    private class Baglanti : ServiceConnection {
        private val baglayici = CompletableDeferred<IBinder?>()
        suspend fun bekle(): IBinder? = baglayici.await()
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            baglayici.complete(service)
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            baglayici.complete(null)
        }
        override fun onBindingDied(name: ComponentName?) {
            baglayici.complete(null)
        }
        override fun onNullBinding(name: ComponentName?) {
            baglayici.complete(null)
        }
    }
}
