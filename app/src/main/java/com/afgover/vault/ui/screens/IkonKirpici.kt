package com.afgover.vault.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.afgover.vault.R
import com.afgover.vault.ikon.IkonBicimi
import com.afgover.vault.ikon.ResimCozucu
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Yakınlaştırmanın üst sınırı: çerçeve kısa kenarın sekizde birini görür. */
private const val EN_COK_YAKINLIK = 8f

/** Yakınlaştırma düğmelerinin bir basıştaki oranı. */
private const val ADIM = 1.25f

/**
 * Kendi ikonu için kırpıcı: resim sürüklenir, iki parmakla ya da düğmelerle
 * yakınlaştırılır; çerçeve listedeki rozetin yuvarlak köşeli karesidir.
 *
 * Durum çerçeveye göre tutulur, ekran boyuna değil: [yakinlik] 1 iken resmin
 * kısa kenarı çerçeveyi tam doldurur (en küçük değerde resim çerçeveye
 * bütünüyle sığar, boşluk saydam kalır); [merkez] resmin ortasının çerçeve
 * ortasından kayması, çerçeve kenarı cinsinden. Ekran dönse de seçim aynı kalır.
 *
 * Gelen resim ham piksellerdir ([ResimCozucu]); burada hiçbir dosya biçimi
 * çözülmez. Çıktı [IkonBicimi.KENAR] kenarlı kare, [onTamam]'a alan metni olarak gider.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IkonKirpici(resim: ResimCozucu.HamResim, onIptal: () -> Unit, onTamam: (String) -> Unit) {
    val kaynak = remember(resim) {
        Bitmap.createBitmap(resim.argb, resim.genislik, resim.yukseklik, Bitmap.Config.ARGB_8888)
    }
    val goruntu = remember(kaynak) { kaynak.asImageBitmap() }
    val w = resim.genislik.toFloat()
    val h = resim.yukseklik.toFloat()
    val enAz = min(w, h) / max(w, h)
    var yakinlik by remember(resim) { mutableFloatStateOf(1f) }
    var merkez by remember(resim) { mutableStateOf(Offset.Zero) }
    var isleniyor by remember { mutableStateOf(false) }
    val kapsam = rememberCoroutineScope()
    val zemin = MaterialTheme.colorScheme.surfaceContainerHighest

    /** Resim çerçeveyi dolduruyorsa çerçeve resmin içinde, sığıyorsa resim çerçevenin içinde kalır. */
    fun sinirla(m: Offset, y: Float): Offset {
        val lx = abs(w / min(w, h) * y - 1f) / 2f
        val ly = abs(h / min(w, h) * y - 1f) / 2f
        return Offset(m.x.coerceIn(-lx, lx), m.y.coerceIn(-ly, ly))
    }

    BackHandler(onBack = onIptal)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.icon_crop_title)) },
                navigationIcon = {
                    IconButton(onClick = onIptal) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.settings_cancel))
                    }
                }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds()
                    .background(Color.Black)
            ) {
                Canvas(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(resim) {
                            detectTransformGestures { odak, kayma, oran, _ ->
                                val f = (min(size.width, size.height) - 48.dp.toPx()).coerceAtLeast(1f)
                                val yeni = (yakinlik * oran).coerceIn(enAz, EN_COK_YAKINLIK)
                                val z = yeni / yakinlik
                                // Parmakların altındaki nokta yerinde kalsın.
                                val c = (odak - Offset(size.width / 2f, size.height / 2f)) / f
                                merkez = sinirla(c - (c - merkez) * z + kayma / f, yeni)
                                yakinlik = yeni
                            }
                        }
                ) {
                    val f = (min(size.width, size.height) - 48.dp.toPx()).coerceAtLeast(1f)
                    val s = f / min(w, h) * yakinlik
                    val dw = w * s
                    val dh = h * s
                    val cx = size.width / 2f + merkez.x * f
                    val cy = size.height / 2f + merkez.y * f
                    val sol = size.width / 2f - f / 2f
                    val ust = size.height / 2f - f / 2f
                    val delik = Path().apply { addRoundRect(RoundRect(sol, ust, sol + f, ust + f, CornerRadius(f / 3f))) }
                    // Saydam kalan yer listede rozetin zemininde görünür; burada da öyle.
                    drawPath(delik, zemin)
                    drawImage(
                        goruntu,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(resim.genislik, resim.yukseklik),
                        dstOffset = IntOffset((cx - dw / 2f).roundToInt(), (cy - dh / 2f).roundToInt()),
                        dstSize = IntSize(max(1, dw.roundToInt()), max(1, dh.roundToInt())),
                        filterQuality = FilterQuality.Low
                    )
                    clipPath(delik, clipOp = ClipOp.Difference) { drawRect(Color.Black.copy(alpha = 0.62f)) }
                    drawPath(delik, Color.White.copy(alpha = 0.9f), style = Stroke(width = 2.dp.toPx()))
                }
            }
            Text(
                stringResource(R.string.icon_crop_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)
            ) {
                // Sıkıştırmanın yanında düğmeler: tek parmakla ya da erişilebilirlik
                // araçlarıyla da yakınlaştırılabilsin. Çerçevenin ortası yerinde kalır.
                fun yakinlastir(oran: Float) {
                    val yeni = (yakinlik * oran).coerceIn(enAz, EN_COK_YAKINLIK)
                    merkez = sinirla(merkez * (yeni / yakinlik), yeni)
                    yakinlik = yeni
                }
                IconButton(onClick = { yakinlastir(1f / ADIM) }, enabled = yakinlik > enAz) {
                    Icon(Icons.Filled.ZoomOut, contentDescription = stringResource(R.string.icon_crop_zoom_out))
                }
                IconButton(onClick = { yakinlastir(ADIM) }, enabled = yakinlik < EN_COK_YAKINLIK) {
                    Icon(Icons.Filled.ZoomIn, contentDescription = stringResource(R.string.icon_crop_zoom_in))
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = onIptal) { Text(stringResource(R.string.settings_cancel)) }
                Spacer(Modifier.width(12.dp))
                Button(
                    enabled = !isleniyor,
                    onClick = {
                        isleniyor = true
                        val y = yakinlik
                        val m = merkez
                        kapsam.launch {
                            val metin = withContext(Dispatchers.Default) {
                                IkonBicimi.metne(IkonBicimi.yaz(kirp(kaynak, y, m), IkonBicimi.KENAR))
                            }
                            onTamam(metin)
                        }
                    }
                ) { Text(stringResource(R.string.icon_crop_use)) }
            }
        }
    }
}

/**
 * Çerçevenin gördüğü kareyi [IkonBicimi.KENAR] kenarlı ARGB'ye çevirir.
 * Büyük küçültme tek adımda çift doğrusal süzmeyle tırtıklı çıkar; önce
 * yarıya yarıya inilir. Resmin dışında kalan yer saydamdır.
 */
private fun kirp(kaynak: Bitmap, yakinlik: Float, merkez: Offset): IntArray {
    val t = IkonBicimi.KENAR
    val w = kaynak.width.toFloat()
    val h = kaynak.height.toFloat()
    var kx = min(w, h) / yakinlik
    var ky = kx
    var x0 = w / 2f - merkez.x * kx - kx / 2f
    var y0 = h / 2f - merkez.y * ky - ky / 2f
    var bmp = kaynak
    while (kx > 2 * t && ky > 2 * t && bmp.width >= 2 && bmp.height >= 2) {
        val yeni = Bitmap.createScaledBitmap(bmp, bmp.width / 2, bmp.height / 2, true)
        val ox = yeni.width.toFloat() / bmp.width
        val oy = yeni.height.toFloat() / bmp.height
        if (bmp !== kaynak) bmp.recycle()
        bmp = yeni
        x0 *= ox
        kx *= ox
        y0 *= oy
        ky *= oy
    }
    val hedef = Bitmap.createBitmap(t, t, Bitmap.Config.ARGB_8888)
    val m = Matrix().apply {
        setTranslate(-x0, -y0)
        postScale(t / kx, t / ky)
    }
    AndroidCanvas(hedef).drawBitmap(bmp, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
    if (bmp !== kaynak) bmp.recycle()
    val argb = IntArray(t * t)
    hedef.getPixels(argb, 0, t, 0, 0, t, t)
    hedef.recycle()
    return argb
}
