package com.afgover.vault.ikon

import com.afgover.vault.data.EntryData
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import kotlin.random.Random

/**
 * Kendi ikonu biçimi ([IkonBicimi]): ortak değerler (`bicim/vektorler/ikon.json`,
 * iOS da aynılarını okur), yazıp okuma ve dar alt kümenin dışını reddetme.
 */
class IkonBicimiTest {

    private val kok = File("../bicim/vektorler")
    private fun JSONArray.nesneler() = (0 until length()).map { getJSONObject(it) }

    /** Satır satır ARGB'nin büyük uçlu baytlarının SHA-256'sı (vektör dosyasındaki tanım). */
    private fun ozet(argb: IntArray): String {
        val b = ByteBuffer.allocate(argb.size * 4)
        b.asIntBuffer().put(argb)
        return MessageDigest.getInstance("SHA-256").digest(b.array()).joinToString("") { "%02x".format(it) }
    }

    private fun vektorler() = JSONObject(File(kok, "ikon.json").readText(Charsets.UTF_8))

    @Test
    fun `ortak gecerli ikonlar ayni piksellerle okunur`() {
        val gecerli = vektorler().getJSONArray("gecerli").nesneler()
        assertTrue(gecerli.size >= 3)
        gecerli.forEach { v ->
            val ikon = IkonBicimi.metinden(v.getString("metin"))
            assertNotNull(v.getString("ad"), ikon)
            assertEquals(v.getString("ad"), v.getInt("kenar"), ikon!!.kenar)
            assertEquals(v.getString("ad"), v.getString("argb_sha256"), ozet(ikon.argb))
        }
    }

    @Test
    fun `ortak gecersiz ikonlar okunmaz`() {
        val gecersiz = vektorler().getJSONArray("gecersiz").nesneler()
        assertTrue(gecersiz.size >= 15)
        gecersiz.forEach { v ->
            assertNull(v.getString("ad"), IkonBicimi.metinden(v.getString("metin")))
        }
    }

    private fun rastgele(kenar: Int, saydam: Boolean, tohum: Int): IntArray {
        val r = Random(tohum)
        return IntArray(kenar * kenar) { i ->
            // Yarısı düz renkli bölgeler (süzgeçler sıkıştırsın), yarısı gürültü.
            val renk = if (i % kenar < kenar / 2) (i / kenar) * 0x010203 else r.nextInt()
            val a = if (saydam) r.nextInt(256) else 0xFF
            (a shl 24) or (renk and 0xFFFFFF)
        }
    }

    @Test
    fun `saydamsiz resim RGB, saydamli resim RGBA yazilir ve aynen okunur`() {
        for (saydam in listOf(false, true)) {
            val argb = rastgele(IkonBicimi.KENAR, saydam, if (saydam) 7 else 3)
            val png = IkonBicimi.yaz(argb, IkonBicimi.KENAR)
            // IHDR'deki renk türü: imza (8) + uzunluk ve tür (8) + 9
            assertEquals(if (saydam) 6 else 2, png[25].toInt())
            val geri = IkonBicimi.metinden(IkonBicimi.metne(png))
            assertNotNull(geri)
            assertEquals(IkonBicimi.KENAR, geri!!.kenar)
            assertArrayEquals(argb, geri.argb)
        }
    }

    /**
     * Başka bir PNG okuyucusu: JDK'nın ImageIO'su. Test derleme yolu android.jar
     * olduğu için doğrudan görünmez; testler masaüstü JVM'de koştuğundan
     * yansımayla çağrılır.
     */
    private fun jdkIleOku(png: ByteArray, kenar: Int): IntArray {
        val resim = Class.forName("javax.imageio.ImageIO")
            .getMethod("read", java.io.InputStream::class.java)
            .invoke(null, ByteArrayInputStream(png))
        assertNotNull(resim)
        val getRGB = resim!!.javaClass.getMethod("getRGB", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        return IntArray(kenar * kenar) { i -> getRGB.invoke(resim, i % kenar, i / kenar) as Int }
    }

    @Test
    fun `yazilan PNG standart, baska bir okuyucu da ayni pikselleri gorur`() {
        for (saydam in listOf(false, true)) {
            val argb = rastgele(IkonBicimi.KENAR, saydam, 11)
            assertArrayEquals(argb, jdkIleOku(IkonBicimi.yaz(argb, IkonBicimi.KENAR), IkonBicimi.KENAR))
        }
    }

    @Test
    fun `fotograf benzeri ikon kayit sinirinin cok altinda kalir`() {
        // En kötü durum: her pikseli gürültü olan saydam ikon.
        val r = Random(5)
        val gurultu = IntArray(IkonBicimi.KENAR * IkonBicimi.KENAR) { r.nextInt() }
        val metin = IkonBicimi.metne(IkonBicimi.yaz(gurultu, IkonBicimi.KENAR))
        assertTrue("${metin.length}", metin.length < 100_000)
    }

    @Test
    fun `sinirlar ve bozuk girdiler`() {
        assertNull(IkonBicimi.metinden(""))
        assertNull(IkonBicimi.metinden("A".repeat(500_000)))
        assertNull(IkonBicimi.oku(ByteArray(0)))
        assertThrows(IllegalArgumentException::class.java) { IkonBicimi.yaz(IntArray(8 * 8), 8) }
        assertThrows(IllegalArgumentException::class.java) { IkonBicimi.yaz(IntArray(10), 16) }
        // Geçerli bir ikonun herhangi bir baytını bozmak ya null verir ya da
        // (piksel baytıysa) yine 16×16 bir ikon: asla istisna ya da başka boyut.
        val png = Base64.getDecoder().decode(vektorler().getJSONArray("gecerli").getJSONObject(1).getString("metin"))
        for (i in png.indices) {
            val bozuk = png.copyOf().also { it[i] = (it[i].toInt() xor 0x5A).toByte() }
            val sonuc = IkonBicimi.oku(bozuk)
            if (sonuc != null) assertEquals(20, sonuc.kenar)
        }
        // Kesilmiş her önek reddedilir.
        for (n in 0 until png.size) assertNull(IkonBicimi.oku(png.copyOf(n)))
    }

    @Test
    fun `kayit verisinde icon alani yazilir, okunur, bossa yazilmaz`() {
        val metin = IkonBicimi.metne(IkonBicimi.yaz(rastgele(16, false, 1), 16))
        assertEquals(metin, EntryData.fromJson(EntryData(icon = metin).toJson()).icon)
        assertFalse(EntryData().toJson().has("icon"))
        // Çözülemeyen değer de korunur (daha yeni bir sürümün yazdığı olabilir).
        assertEquals("gelecek-bicim", EntryData.fromJson(EntryData(icon = "gelecek-bicim").toJson()).icon)
    }
}
