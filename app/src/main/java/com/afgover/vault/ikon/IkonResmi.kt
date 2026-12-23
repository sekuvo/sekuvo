package com.afgover.vault.ikon

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/** Alan metni → ekranda çizilecek resim; boş ya da çözülemezse null (bkz. [IkonBicimi]). */
fun ikonResmi(metin: String): ImageBitmap? = IkonBicimi.metinden(metin)?.let {
    Bitmap.createBitmap(it.argb, it.kenar, it.kenar, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** Seçicideki "Kendi ikonların" öğesi: alan metni ve çözülmüş resmi. */
class KendiIkon(val metin: String, val resim: ImageBitmap)

/** Kasadaki ikonlar: kayıt kimliği → resim, bir de farklı ikonların listesi. */
class IkonTablosu(val kayitlar: Map<Long, ImageBitmap>, val farkli: List<KendiIkon>) {
    companion object {
        val BOS = IkonTablosu(emptyMap(), emptyList())
    }
}
