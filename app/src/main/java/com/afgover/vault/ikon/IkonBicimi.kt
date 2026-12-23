package com.afgover.vault.ikon

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs

/**
 * Kaydın kendi ikonu: verinin `icon` alanındaki base64 PNG (bicim/README.md §4).
 *
 * Bilerek dar bir PNG alt kümesi: kare, 8 bit RGB ya da RGBA, aralıksız
 * (interlace yok), yalnız IHDR, IDAT ve IEND parçaları. Yazan da okuyan da
 * burası. Okuma sistemin resim çözücülerine (Skia, libpng) hiç gitmez: saf
 * Kotlin ve zlib. Yedekten, aktarımdan ya da başka bir sürümden gelen bir
 * ikon ne içerirse içersin, kasanın sürecinde varabileceği yer ya doğru bir
 * resim ya da "ikon yok"tur.
 *
 * Kullanıcının seçtiği asıl fotoğraf burada değil, yalıtılmış süreçte
 * çözülür ([ResimCozucu]); buraya yalnız kırpılıp küçültülmüş pikseller gelir.
 */
object IkonBicimi {

    /** Yazılan ikonun kenarı (piksel): listede 42 dp, 3x ekranda ~126 piksel. */
    const val KENAR = 128

    /** Okunan ikonun kenar sınırları; daha büyük yazacak bir sürüme yer bırakır. */
    const val MIN_KENAR = 16
    const val MAX_KENAR = 256

    /** PNG baytları için üst sınır. En kötü 256×256 RGBA bile altında kalır. */
    private const val MAX_BAYT = 300_000

    /** Base64 metin için üst sınır (MAX_BAYT'ın base64 boyu). */
    private const val MAX_METIN = (MAX_BAYT + 2) / 3 * 4

    private val IMZA = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

    /** Çözülmüş ikon: kenar ve satır satır ARGB pikseller. */
    class Ikon(val kenar: Int, val argb: IntArray)

    fun metne(png: ByteArray): String = Base64.getEncoder().encodeToString(png)

    /** Alan metni → ikon; boş, bozuk ya da biçim dışıysa null. */
    fun metinden(metin: String): Ikon? {
        if (metin.isEmpty() || metin.length > MAX_METIN) return null
        val png = try {
            Base64.getDecoder().decode(metin)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return oku(png)
    }

    /**
     * Kare ARGB pikselleri PNG'ye yazar. Hiç saydam piksel yoksa RGB (renk
     * türü 2), varsa RGBA (6). Her satır için PNG'nin önerdiği sezgiyle beş
     * süzgeçten en iyi sıkışanı seçilir.
     */
    fun yaz(argb: IntArray, kenar: Int): ByteArray {
        require(kenar in MIN_KENAR..MAX_KENAR && argb.size == kenar * kenar)
        val saydam = argb.any { (it ushr 24) != 0xFF }
        val bpp = if (saydam) 4 else 3
        val satirBoyu = kenar * bpp
        val ham = ByteArray(kenar * (1 + satirBoyu))
        var onceki = ByteArray(satirBoyu)
        var satir = ByteArray(satirBoyu)
        val adaylar = Array(5) { ByteArray(satirBoyu) }
        for (y in 0 until kenar) {
            for (x in 0 until kenar) {
                val p = argb[y * kenar + x]
                val i = x * bpp
                satir[i] = (p shr 16).toByte()
                satir[i + 1] = (p shr 8).toByte()
                satir[i + 2] = p.toByte()
                if (bpp == 4) satir[i + 3] = (p ushr 24).toByte()
            }
            var enIyi = 0
            var enKucuk = Long.MAX_VALUE
            for (f in 0..4) {
                suz(f, satir, onceki, bpp, adaylar[f])
                var toplam = 0L
                for (b in adaylar[f]) toplam += abs(b.toInt())
                if (toplam < enKucuk) {
                    enKucuk = toplam
                    enIyi = f
                }
            }
            val o = y * (1 + satirBoyu)
            ham[o] = enIyi.toByte()
            System.arraycopy(adaylar[enIyi], 0, ham, o + 1, satirBoyu)
            val t = onceki
            onceki = satir
            satir = t
        }
        val ihdr = ByteArray(13).also {
            int(it, 0, kenar)
            int(it, 4, kenar)
            it[8] = 8
            it[9] = if (saydam) 6 else 2
        }
        val out = ByteArrayOutputStream()
        out.write(IMZA)
        parca(out, "IHDR", ihdr)
        parca(out, "IDAT", sikistir(ham))
        parca(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    /** PNG baytları → ikon; alt kümenin dışındaki her şey null. */
    fun oku(png: ByteArray): Ikon? = try {
        okuYaDaDur(png)
    } catch (e: DataFormatException) {
        null
    } catch (e: IndexOutOfBoundsException) {
        null
    }

    private fun okuYaDaDur(png: ByteArray): Ikon? {
        if (png.size < IMZA.size + 3 * 12 + 13 || png.size > MAX_BAYT) return null
        for (i in IMZA.indices) if (png[i] != IMZA[i]) return null
        var p = IMZA.size
        var kenar = 0
        var bpp = 0
        val idat = ByteArrayOutputStream()
        // 0: IHDR beklenir · 1: ilk IDAT · 2: IDAT ya da IEND · 3: IEND okundu
        var asama = 0
        while (p < png.size) {
            if (asama == 3 || png.size - p < 12) return null
            val uzunluk = int(png, p)
            if (uzunluk < 0 || uzunluk > png.size - p - 12) return null
            val crc = CRC32().apply { update(png, p + 4, 4 + uzunluk) }.value
            if (crc != (int(png, p + 8 + uzunluk).toLong() and 0xFFFFFFFFL)) return null
            val veri = p + 8
            when (String(png, p + 4, 4, Charsets.ISO_8859_1)) {
                "IHDR" -> {
                    if (asama != 0 || uzunluk != 13) return null
                    val genislik = int(png, veri)
                    val yukseklik = int(png, veri + 4)
                    if (genislik != yukseklik || genislik !in MIN_KENAR..MAX_KENAR) return null
                    if (png[veri + 8].toInt() != 8) return null
                    bpp = when (png[veri + 9].toInt()) {
                        2 -> 3
                        6 -> 4
                        else -> return null
                    }
                    // Sıkıştırma, süzgeç yöntemi ve aralık: üçü de 0 olmalı.
                    if (png[veri + 10].toInt() != 0 || png[veri + 11].toInt() != 0 || png[veri + 12].toInt() != 0) return null
                    kenar = genislik
                    asama = 1
                }
                "IDAT" -> {
                    if (asama != 1 && asama != 2) return null
                    idat.write(png, veri, uzunluk)
                    asama = 2
                }
                "IEND" -> {
                    if (asama != 2 || uzunluk != 0) return null
                    asama = 3
                }
                else -> return null
            }
            p += 12 + uzunluk
        }
        if (asama != 3) return null
        val satirBoyu = kenar * bpp
        val ham = ac(idat.toByteArray(), kenar * (1 + satirBoyu)) ?: return null
        val argb = IntArray(kenar * kenar)
        var onceki = ByteArray(satirBoyu)
        var satir = ByteArray(satirBoyu)
        for (y in 0 until kenar) {
            val o = y * (1 + satirBoyu)
            val f = ham[o].toInt()
            if (f !in 0..4) return null
            coz(f, ham, o + 1, onceki, bpp, satir)
            for (x in 0 until kenar) {
                val i = x * bpp
                val a = if (bpp == 4) satir[i + 3].toInt() and 0xFF else 0xFF
                argb[y * kenar + x] = (a shl 24) or
                    ((satir[i].toInt() and 0xFF) shl 16) or
                    ((satir[i + 1].toInt() and 0xFF) shl 8) or
                    (satir[i + 2].toInt() and 0xFF)
            }
            val t = onceki
            onceki = satir
            satir = t
        }
        return Ikon(kenar, argb)
    }

    /** Satırı [f] süzgeciyle [hedef]e yazar (PNG §9.2). */
    private fun suz(f: Int, satir: ByteArray, onceki: ByteArray, bpp: Int, hedef: ByteArray) {
        for (i in satir.indices) {
            val x = satir[i].toInt() and 0xFF
            val a = if (i >= bpp) satir[i - bpp].toInt() and 0xFF else 0
            val b = onceki[i].toInt() and 0xFF
            val c = if (i >= bpp) onceki[i - bpp].toInt() and 0xFF else 0
            hedef[i] = when (f) {
                0 -> x
                1 -> x - a
                2 -> x - b
                3 -> x - ((a + b) ushr 1)
                else -> x - paeth(a, b, c)
            }.toByte()
        }
    }

    /** Süzülmüş satırı ([ham], [bas]'tan) geri açar; sonuç [satir]a yazılır. */
    private fun coz(f: Int, ham: ByteArray, bas: Int, onceki: ByteArray, bpp: Int, satir: ByteArray) {
        for (i in satir.indices) {
            val x = ham[bas + i].toInt() and 0xFF
            val a = if (i >= bpp) satir[i - bpp].toInt() and 0xFF else 0
            val b = onceki[i].toInt() and 0xFF
            val c = if (i >= bpp) onceki[i - bpp].toInt() and 0xFF else 0
            satir[i] = when (f) {
                0 -> x
                1 -> x + a
                2 -> x + b
                3 -> x + ((a + b) ushr 1)
                else -> x + paeth(a, b, c)
            }.toByte()
        }
    }

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = abs(p - a)
        val pb = abs(p - b)
        val pc = abs(p - c)
        return if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
    }

    private fun sikistir(veri: ByteArray): ByteArray {
        val d = Deflater(Deflater.BEST_COMPRESSION)
        try {
            d.setInput(veri)
            d.finish()
            val out = ByteArrayOutputStream(veri.size / 2 + 64)
            val tampon = ByteArray(16 * 1024)
            while (!d.finished()) out.write(tampon, 0, d.deflate(tampon))
            return out.toByteArray()
        } finally {
            d.end()
        }
    }

    /**
     * zlib akışını açar; tam [beklenen] bayt çıkmalı. Eksik, fazla ya da
     * sonu (Adler-32) bozuk akış null. Çıktı tamponu sabit olduğu için
     * sıkıştırma bombası belleği şişiremez.
     */
    private fun ac(veri: ByteArray, beklenen: Int): ByteArray? {
        val inf = Inflater()
        try {
            inf.setInput(veri)
            val out = ByteArray(beklenen)
            var n = 0
            while (n < beklenen) {
                val k = inf.inflate(out, n, beklenen - n)
                if (k == 0) return null
                n += k
            }
            if (!inf.finished() && (inf.inflate(ByteArray(1)) != 0 || !inf.finished())) return null
            if (inf.remaining != 0) return null
            return out
        } finally {
            inf.end()
        }
    }

    private fun parca(out: ByteArrayOutputStream, tur: String, veri: ByteArray) {
        val bas = ByteArray(8)
        int(bas, 0, veri.size)
        val turBayt = tur.toByteArray(Charsets.ISO_8859_1)
        System.arraycopy(turBayt, 0, bas, 4, 4)
        out.write(bas)
        out.write(veri)
        val crc = CRC32().apply { update(turBayt); update(veri) }.value
        out.write(ByteArray(4).also { int(it, 0, crc.toInt()) })
    }

    private fun int(b: ByteArray, i: Int): Int =
        ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or
            ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)

    private fun int(b: ByteArray, i: Int, v: Int) {
        b[i] = (v ushr 24).toByte()
        b[i + 1] = (v ushr 16).toByte()
        b[i + 2] = (v ushr 8).toByte()
        b[i + 3] = v.toByte()
    }
}
