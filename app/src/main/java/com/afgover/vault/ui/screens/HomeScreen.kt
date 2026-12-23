package com.afgover.vault.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.afgover.vault.data.NoteKind
import com.afgover.vault.data.EntrySort
import com.afgover.vault.data.priorityKey
import com.afgover.vault.data.EntryType
import com.afgover.vault.ui.LockState
import com.afgover.vault.ui.VaultViewModel
import androidx.compose.ui.res.stringResource
import com.afgover.vault.R
import com.afgover.vault.core.Brands

fun EntryType.icon(): ImageVector = when (this) {
    EntryType.LOGIN -> Icons.Filled.Key
    EntryType.EVERYDAY -> Icons.Filled.Badge
    EntryType.CARD -> Icons.Filled.CreditCard
    EntryType.NOTE -> Icons.AutoMirrored.Filled.Note
}

@Composable
fun EntryType.label(): String = stringResource(
    when (this) {
        EntryType.LOGIN -> R.string.type_login
        EntryType.EVERYDAY -> R.string.type_everyday
        EntryType.CARD -> R.string.type_card
        EntryType.NOTE -> R.string.type_note
    }
)

/** Tür kimlik rengi: liste ve detayda ikon kapsülünü boyar, taramayı hızlandırır. */
@Composable
fun EntryType.renk(): Color = when (this) {
    EntryType.LOGIN -> MaterialTheme.colorScheme.primary
    EntryType.EVERYDAY -> Color(0xFF63C7B2)
    EntryType.CARD -> MaterialTheme.colorScheme.tertiary
    EntryType.NOTE -> Color(0xFFB08FE0)
}

/** Güvenli not alt türünün ikonu — kartta ne olduğu bir bakışta görünür. */
fun NoteKind.icon(): ImageVector = when (this) {
    NoteKind.GENEL -> Icons.AutoMirrored.Filled.Note
    NoteKind.BETIK -> Icons.Filled.Terminal
    NoteKind.ANAHTAR -> Icons.Filled.VpnKey
    NoteKind.PARMAK_IZI -> Icons.Filled.Fingerprint
    NoteKind.KURTARMA -> Icons.Filled.HealthAndSafety
    NoteKind.YAPILANDIRMA -> Icons.Filled.DataObject
}

/** Yumuşak renkli kapsül içinde tür ikonu. */
@Composable
fun TypeBadge(type: EntryType, kind: NoteKind = NoteKind.GENEL, size: Int = 42) {
    val renk = type.renk()
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(RoundedCornerShape(size.dp / 3))
            .background(renk.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            if (type == EntryType.NOTE) kind.icon() else type.icon(),
            contentDescription = null,
            tint = renk,
            modifier = Modifier.size((size * 0.55).dp)
        )
    }
}

/**
 * Öncelik numarası rozeti. Satırın sağ ucunda, şimşeğin sağında durur
 * (kullanıcı kararı): numaralar tek bir kenara dizilince liste yukarıdan
 * aşağı taranabiliyor, başlık uzunluğuna göre kayan bir noktada değil.
 * Numarasız kayıtta hiç çizilmez — sıfır göstermek, "önceliği yok" ile
 * "önceliği 0" arasında olmayan bir fark uydururdu.
 */
@Composable
fun PriorityBadge(oncelik: Int) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 6.dp, vertical = 1.dp)
    ) {
        Text(
            oncelik.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: VaultViewModel,
    onOpen: (Long) -> Unit,
    onAdd: (EntryType) -> Unit,
    onSettings: () -> Unit,
    onAnchor: () -> Unit
) {
    val entries by viewModel.entries.collectAsState()
    val entriesLoaded by viewModel.entriesLoaded.collectAsState()
    val markalar by viewModel.brands.collectAsState()
    val ikonTablosu by viewModel.ikonTablosu.collectAsState()
    val tags by viewModel.tags.collectAsState()
    // Arama, süzgeçler ve kaydırma konumu ViewModel'de: kayda gidip dönünce
    // ekran baştan kurulsa da korunurlar, kilitte silinirler (ListeDurumu).
    val liste = viewModel.liste
    val query = liste.arama
    val filterType = liste.tur
    val filterTagIds = liste.etiketler
    val listeKonumu = rememberLazyListState(liste.ilkSatir, liste.ilkSatirPayi)
    DisposableEffect(listeKonumu) {
        onDispose {
            // Kilitlenirken ekran kapanıyorsa konum geri yazılmaz: kilit onu az
            // önce sildi ve kasa yeniden açılınca liste baştan başlamalı.
            if (viewModel.lockState == LockState.UNLOCKED) {
                liste.ilkSatir = listeKonumu.firstVisibleItemIndex
                liste.ilkSatirPayi = listeKonumu.firstVisibleItemScrollOffset
            }
        }
    }
    var addMenuOpen by remember { mutableStateOf(false) }
    var showGenerator by remember { mutableStateOf(false) }
    var manageTags by remember { mutableStateOf(false) }
    var showPasteImport by remember { mutableStateOf(false) }
    var qrTarama by remember { mutableStateOf(false) }
    var qrZarf by remember { mutableStateOf("") }
    var showTransferWizard by remember { mutableStateOf(false) }
    var sortMenuOpen by remember { mutableStateOf(false) }

    // Seçimler daraltarak birleşir: tür VE seçili etiketlerin tamamı.
    // Sıra kullanıcının seçtiği düzendir (klavyeyle aynı — EntrySort).
    val filtered = entries.filter { item ->
        (query.isBlank() || item.title.contains(query, ignoreCase = true)) &&
            (filterType == null || item.type == filterType) &&
            filterTagIds.all { it in item.tagIds }
    }.let { list ->
        when (viewModel.sort) {
            EntrySort.TITLE_ASC -> list.sortedBy { it.title.lowercase() }
            EntrySort.TITLE_DESC -> list.sortedByDescending { it.title.lowercase() }
            EntrySort.UPDATED_DESC -> list.sortedByDescending { it.updatedAt }
            EntrySort.CREATED_DESC -> list.sortedByDescending { it.createdAt }
            EntrySort.TYPE -> list.sortedWith(
                compareBy({ it.type.ordinal }, { it.title.lowercase() })
            )
            EntrySort.MANUAL -> list.sortedWith(
                compareBy({ priorityKey(it.sortIndex) }, { it.title.lowercase() })
            )
        }
    }

    // Etiket satırı seçili türe göre daralır: bir tür seçiliyken yalnız O
    // TÜRDEKİ kayıtlarda geçen etiketler görünür, seçim yokken hepsi. Kaynak
    // arama sonucu değil `entries` — aramaya göre de daraltmak, kullanıcı
    // yazarken çip satırının altından kaymasına yol açardı.
    val gorunenEtiketler = if (filterType == null) tags else {
        val kullanilan = entries
            .filter { it.type == filterType }
            .flatMapTo(mutableSetOf()) { it.tagIds }
        tags.filter { it.id in kullanilan }
    }

    // Görünmez süzgeç bırakma: seçili bir etiket tür değişince listeden
    // düşerse seçimi de düşer. Aksi hâlde liste boşalır ve boşaltan çip
    // ekranda olmadığı için kullanıcı onu geri alamaz.
    LaunchedEffect(gorunenEtiketler) {
        filterTagIds.retainAll { id -> gorunenEtiketler.any { it.id == id } }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.app_name))
                        Box {
                            IconButton(onClick = { sortMenuOpen = true }) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Sort,
                                    contentDescription = stringResource(
                                        R.string.home_sort_cd,
                                        stringResource(viewModel.sort.labelRes)
                                    )
                                )
                            }
                            DropdownMenu(
                                expanded = sortMenuOpen,
                                onDismissRequest = { sortMenuOpen = false }
                            ) {
                                EntrySort.entries.forEach { secenek ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(secenek.labelRes)) },
                                        leadingIcon = {
                                            if (viewModel.sort == secenek) {
                                                Icon(
                                                    Icons.Filled.Check,
                                                    contentDescription =
                                                        stringResource(R.string.home_selected)
                                                )
                                            }
                                        },
                                        onClick = {
                                            viewModel.selectSort(secenek)
                                            sortMenuOpen = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                },
                actions = {
                    // Araç çıpası: kasa içeriği değil, indirdiğin aracın kimlik
                    // ölçüsü. Kendi düğmesi var çünkü listede aranacak bir şey
                    // değil — lazım olduğunda doğrudan gidilir.
                    IconButton(onClick = onAnchor) {
                        Icon(
                            Icons.Filled.Fingerprint,
                            contentDescription = stringResource(R.string.anchor_open_cd)
                        )
                    }
                    IconButton(onClick = { showTransferWizard = true }) {
                        Icon(
                            Icons.Filled.SwapHoriz,
                            contentDescription = stringResource(R.string.home_transfer_cd)
                        )
                    }
                    IconButton(onClick = { showGenerator = true }) {
                        Icon(
                            Icons.Filled.Casino,
                            contentDescription = stringResource(R.string.home_generator_cd)
                        )
                    }
                    IconButton(onClick = { viewModel.lock() }) {
                        Icon(
                            Icons.Filled.Lock,
                            contentDescription = stringResource(R.string.home_lock_cd)
                        )
                    }
                    IconButton(onClick = onSettings) {
                        Icon(
                            Icons.Filled.Settings,
                            contentDescription = stringResource(R.string.home_settings_cd)
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            Column(horizontalAlignment = Alignment.End) {
                DropdownMenu(
                    expanded = addMenuOpen,
                    onDismissRequest = { addMenuOpen = false }
                ) {
                    EntryType.entries.forEach { type ->
                        DropdownMenuItem(
                            text = { Text(type.label()) },
                            leadingIcon = { Icon(type.icon(), contentDescription = null) },
                            onClick = {
                                addMenuOpen = false
                                onAdd(type)
                            }
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.home_import_qr)) },
                        leadingIcon = {
                            Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
                        },
                        onClick = {
                            addMenuOpen = false
                            qrZarf = ""
                            qrTarama = true
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.home_import_text)) },
                        leadingIcon = {
                            Icon(Icons.Filled.ContentPaste, contentDescription = null)
                        },
                        onClick = {
                            addMenuOpen = false
                            showPasteImport = true
                        }
                    )
                }
                FloatingActionButton(
                    onClick = { addMenuOpen = true },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = stringResource(R.string.home_add_cd)
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { liste.arama = it },
                placeholder = { Text(stringResource(R.string.home_search_hint)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                // Arama kalıcı olduğu için tek dokunuşla silinebilmeli.
                trailingIcon = if (query.isEmpty()) null else {
                    {
                        IconButton(onClick = { liste.arama = "" }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.home_search_clear_cd)
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth()
            )
            // Süzgeçler iki SABİT satır: üstte türler, altta etiketler
            // (kullanıcı kararı — serbest sarmalı FlowRow uzun etiket
            // listesinde ekranı kaplıyordu). Satırlar sarmaz, yatay kayar;
            // uzun çip kenarda kesik görünür ve kesik görüntü kayabildiğinin
            // işaretidir. Satır arası boşluk bilinçli olarak sıkı.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                EntryType.entries.forEach { t ->
                    FilterChip(
                        selected = filterType == t,
                        onClick = { liste.tur = if (filterType == t) null else t },
                        label = { Text(t.label()) }
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                gorunenEtiketler.forEach { tag ->
                    TagChip(
                        tag = tag,
                        selected = tag.id in filterTagIds,
                        onToggle = {
                            if (tag.id in filterTagIds) filterTagIds.remove(tag.id)
                            else filterTagIds.add(tag.id)
                        }
                    )
                }
                IconButton(onClick = { manageTags = true }) {
                    Icon(
                        Icons.Filled.Sell,
                        contentDescription = stringResource(R.string.home_manage_tags_cd)
                    )
                }
            }
            Spacer(Modifier.height(4.dp))

            if (filtered.isEmpty() && !entriesLoaded) {
                // Başlıklar şifreli: liste kilit açılınca çözülür. O ana kadar
                // "kasan hazır, ilk kaydını ekle" denmesin.
                Box(Modifier.fillMaxWidth().padding(top = 56.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (filtered.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 56.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        if (entries.isEmpty()) Icons.Filled.Lock else Icons.Filled.Search,
                        contentDescription = null,
                        modifier = Modifier.size(44.dp),
                        tint = MaterialTheme.colorScheme.outlineVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = if (entries.isEmpty())
                            stringResource(R.string.home_empty_vault)
                        else stringResource(R.string.home_empty_filter),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(state = listeKonumu) {
                    items(filtered, key = { it.id }) { item ->
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .clickable { onOpen(item.id) }
                        ) {
                            Row(
                                modifier = Modifier.padding(
                                    start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp
                                ),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val ozelIkon = ikonTablosu.kayitlar[item.id]
                                val marka = markalar[item.id]?.let { Brands.byId(it) }
                                when {
                                    ozelIkon != null -> OzelIkonRozeti(ozelIkon)
                                    marka != null -> BrandBadge(marka)
                                    else -> TypeBadge(item.type, kind = item.noteKind)
                                }
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        item.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    // İkinci satır kaydın "nereye ait olduğunu" toplar:
                                    // türü, öncelik numarası ve etiketleri. Başlık böylece
                                    // yalnız başlık kalıyor ve uzun adlar erken kırpılmıyor
                                    // (kullanıcı kararı).
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            item.type.label(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        item.tagIds.forEach { tid ->
                                            tags.find { it.id == tid }?.let {
                                                Spacer(Modifier.width(6.dp))
                                                // Alt satır bodySmall (14sp) — nokta da o boyda.
                                                TagDot(it.color, it.icon, size = 14)
                                            }
                                        }
                                    }
                                }
                                // Satırın SAĞ UCU: önce şimşek, sonra numara
                                // (kullanıcı kararı). İkisi de kaydın kendisi
                                // değil ayarı olduğu için başlıktan uzakta,
                                // sabit bir yerde duruyorlar; göz numarayı hep
                                // aynı kenarda buluyor. Şimşek eskiden iki
                                // satırı birden kaplıyordu, artık numarayla
                                // aynı yükseklikte ve küçültülmüş.
                                if (item.quick) {
                                    Text(
                                        "⚡",
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.padding(start = 8.dp)
                                    )
                                }
                                if (item.sortIndex > 0) {
                                    Spacer(Modifier.width(8.dp))
                                    PriorityBadge(item.sortIndex)
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(80.dp)) }
                }
            }
        }
    }

    if (showTransferWizard) {
        TransferWizardDialog(viewModel = viewModel, onDismiss = { showTransferWizard = false })
    }

    if (qrTarama) {
        QrScanScreen(
            onEnvelope = { zarf ->
                qrTarama = false
                qrZarf = zarf
                showPasteImport = true
            },
            onCancel = { qrTarama = false }
        )
        return
    }

    if (showPasteImport) {
        PasteImportDialog(
            viewModel = viewModel,
            initialText = qrZarf,
            onDismiss = { showPasteImport = false; qrZarf = "" }
        )
    }

    if (manageTags) {
        TagManageDialog(viewModel = viewModel, tags = tags, onDismiss = { manageTags = false })
    }

    if (showGenerator) {
        val sifreEtiketi = stringResource(R.string.field_password)
        GeneratorDialog(
            onDismiss = { showGenerator = false },
            onCopy = { viewModel.copyToClipboard(sifreEtiketi, it) }
        )
    }
}
