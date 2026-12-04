package uz.konduktir

import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val FARE = 2000L                       // bir marta urish narxi (so'm)
const val COOLDOWN_MS = 4L * 60 * 60 * 1000  // 4 soat

fun som(n: Long): String = String.format(Locale.US, "%,d", n).replace(',', ' ') + " so'm"
fun fmtD(t: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(t))
fun fmtT(t: Long): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(t))

data class Scan(val ok: Boolean, val title: String, val line1: String, val line2: String)

class MainActivity : ComponentActivity(), NfcAdapter.ReaderCallback {

    private lateinit var db: Db
    private var nfc: NfcAdapter? = null
    private var scan by mutableStateOf<Scan?>(null)
    private var bindId by mutableStateOf<Long?>(null)
    private var bindInfo by mutableStateOf("")
    private var tick by mutableIntStateOf(0)
    private var tab by mutableIntStateOf(0)
    private var addWait by mutableStateOf(false)          // yangi o'quvchi: karta kutilmoqda
    private var newUid by mutableStateOf<String?>(null)   // o'qilgan yangi karta
    private var addMsg by mutableStateOf("")
    private var nfcFound by mutableStateOf<Student?>(null) // balansda NFC bilan topilgan o'quvchi
    private var nfcMsg by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        nfc = NfcAdapter.getDefaultAdapter(this)
        setContent { MaterialTheme { App() } }
    }

    override fun onResume() {
        super.onResume()
        nfc?.enableReaderMode(
            this, this,
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or
                NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS,
            null
        )
    }

    override fun onPause() {
        super.onPause()
        nfc?.disableReaderMode(this)
    }

    override fun onTagDiscovered(tag: Tag) {
        val uid = tag.id.joinToString("") { "%02X".format(it) }
        runOnUiThread { onCard(uid) }
    }

    private fun onCard(uid: String) {
        // 1) Karta biriktirish rejimi
        val b = bindId
        if (b != null) {
            if (db.bindCard(b, uid)) {
                bindId = null
                bindInfo = "Karta biriktirildi ($uid)"
            } else {
                bindInfo = "Bu karta boshqa o'quvchiga biriktirilgan"
            }
            tick++
            return
        }
        // 2) Yangi o'quvchi: avval karta o'qiladi, keyin FIO so'raladi
        if (addWait) {
            val ex = db.byUid(uid)
            if (ex != null) {
                addMsg = "Bu karta allaqachon ${ex.fio} ga biriktirilgan"
            } else {
                newUid = uid; addWait = false; addMsg = ""
            }
            return
        }
        // 3) Balans bo'limi: NFC orqali qidirish (pul yechilmaydi)
        if (tab == 2) {
            val f = db.byUid(uid)
            if (f != null) { nfcFound = f; nfcMsg = "" } else nfcMsg = "Karta tanilmadi ($uid)"
            return
        }
        // Skaner bo'limidan boshqa joyda tasodifan pul yechilmasin
        if (tab != 0) return
        // 4) Oddiy skanerlash
        val s = db.byUid(uid)
        if (s == null) {
            scan = Scan(false, "✖ Karta tanilmadi", uid, "O'quvchilar bo'limida kartani biriktiring")
            return
        }
        val now = System.currentTimeMillis()
        val last = db.lastTap(s.id)
        if (last != null && now - last < COOLDOWN_MS) {
            val mins = (COOLDOWN_MS - (now - last) + 59_999) / 60_000
            scan = Scan(
                false, "✖ Rad etildi", "${s.fio} • ${s.sinf}-sinf",
                "4 soat o'tmagan. Yana ${mins / 60} soat ${mins % 60} daqiqadan keyin"
            )
            return
        }
        val newBal = db.charge(s, uid, now, FARE)
        try {
            val f = File(getExternalFilesDir(null), "konduktir_log.xlsx")
            Xlsx.build(reportRows(), FileOutputStream(f))
        } catch (_: Exception) { }
        scan = Scan(
            true, "✔ Qabul qilindi", "${s.fio} • ${s.sinf}-sinf",
            "Yechildi: ${som(FARE)}. Balans: ${som(newBal)}" + if (newBal < 0) " (QARZ)" else ""
        )
        tick++
    }

    private fun reportRows(): List<List<Any>> {
        val head: List<Any> = listOf("Kun", "Soat", "FIO", "Sinf", "NFC karta raqami", "Summa")
        return listOf(head) + db.taps().map {
            listOf<Any>(fmtD(it.vaqt), fmtT(it.vaqt), it.fio, it.sinf, it.kartaUid, it.summa)
        }
    }

    // ---------------- UI ----------------

    @Composable
    private fun App() {
        val titles = listOf("Skaner", "O'quvchilar", "Balans", "Qarzdorlar", "Hisobot")
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                titles.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i; addWait = false; bindId = null; nfcMsg = "" }, text = { Text(t) }) }
            }
            when (tab) {
                0 -> ScanScreen()
                1 -> StudentsScreen()
                2 -> BalanceScreen()
                3 -> DebtorsScreen()
                else -> ReportScreen()
            }
        }
    }

    @Composable
    private fun ScanScreen() {
        val s = scan
        Column(
            Modifier.fillMaxSize().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            val n = nfc
            if (n == null) Text("Bu telefonda NFC yo'q")
            else if (!n.isEnabled) Text("NFC o'chiq. Sozlamalardan yoqing")
            Spacer(Modifier.height(16.dp))
            if (s != null) {
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = if (s.ok) Color(0xFFC8E6C9) else Color(0xFFFFCDD2))
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(s.title, style = MaterialTheme.typography.headlineMedium)
                        Text(s.line1, style = MaterialTheme.typography.titleLarge)
                        Text(s.line2, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
            Text(
                if (s == null) "Kartani telefon orqasiga yaqinlashtiring" else "Keyingi kartani tekkizing",
                style = MaterialTheme.typography.headlineSmall
            )
        }
    }

    @Composable
    private fun StudentsScreen() {
        var fio by remember { mutableStateOf("") }
        var sinf by remember { mutableStateOf("") }
        var del by remember { mutableStateOf<Student?>(null) }
        val list = remember(tick) { db.students() }

        del?.let { d ->
            AlertDialog(
                onDismissRequest = { del = null },
                title = { Text("O'chirish") },
                text = { Text("${d.fio} o'chirilsinmi?") },
                confirmButton = { TextButton(onClick = { db.deleteStudent(d.id); del = null; tick++ }) { Text("Ha") } },
                dismissButton = { TextButton(onClick = { del = null }) { Text("Yo'q") } }
            )
        }

        LazyColumn(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (bindId != null) {
                        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF59D))) {
                            Row(Modifier.padding(12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Kartani telefon orqasiga yaqinlashtiring…", Modifier.weight(1f))
                                TextButton(onClick = { bindId = null }) { Text("Bekor") }
                            }
                        }
                    }
                    if (bindInfo.isNotEmpty()) Text(bindInfo)
                    Text("Yangi o'quvchi", style = MaterialTheme.typography.titleMedium)
                    val nu = newUid
                    if (nu == null && !addWait) {
                        Button(onClick = { addWait = true; addMsg = "" }) { Text("Yangi o'quvchi qo'shish") }
                    }
                    if (addWait) {
                        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF59D))) {
                            Row(Modifier.padding(12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Avval kartani telefon orqasiga yaqinlashtiring…", Modifier.weight(1f))
                                TextButton(onClick = { addWait = false }) { Text("Bekor") }
                            }
                        }
                    }
                    if (addMsg.isNotEmpty()) Text(addMsg)
                    if (nu != null) {
                        Text("✔ Karta o'qildi: $nu")
                        OutlinedTextField(fio, { fio = it }, label = { Text("Familiya Ism (FIO)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(sinf, { sinf = it }, label = { Text("Sinf raqami (masalan 5A)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Row {
                            Button(
                                onClick = {
                                    if (fio.isNotBlank() && sinf.isNotBlank()) {
                                        if (db.addStudent(fio.trim(), sinf.trim(), nu)) {
                                            addMsg = "O'quvchi qo'shildi"
                                            newUid = null; fio = ""; sinf = ""; tick++
                                        } else addMsg = "Bu karta band"
                                    } else addMsg = "FIO va sinfni kiriting"
                                }
                            ) { Text("Saqlash") }
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = { newUid = null; fio = ""; sinf = "" }) { Text("Bekor") }
                        }
                    }
                    HorizontalDivider()
                }
            }
            items(list) { s ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${s.fio} — ${s.sinf}-sinf", style = MaterialTheme.typography.titleMedium)
                        Text("Karta: " + when {
                            s.kartaUid == null -> "biriktirilmagan"
                            s.kartaNomi.isBlank() -> s.kartaUid
                            else -> "${s.kartaNomi} (${s.kartaUid})"
                        })
                        Text("Balans: ${som(s.balans)}")
                        Row {
                            Button(onClick = { bindId = s.id; bindInfo = "" }) {
                                Text(if (s.kartaUid == null) "Karta biriktirish" else "Kartani almashtirish")
                            }
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = { del = s }) { Text("O'chirish") }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun BalanceScreen() {
        var q by remember { mutableStateOf("") }
        var sel by remember { mutableStateOf<Student?>(null) }
        var amt by remember { mutableStateOf("") }
        val list = remember(tick, q) { db.students().filter { it.fio.contains(q, ignoreCase = true) } }

        val nf = nfcFound
        LaunchedEffect(nf) {
            if (nf != null) { sel = nf; amt = ""; q = ""; nfcFound = null }
        }

        sel?.let { s ->
            AlertDialog(
                onDismissRequest = { sel = null },
                title = { Text(s.fio) },
                text = {
                    Column {
                        Text("Hozirgi balans: ${som(s.balans)}")
                        OutlinedTextField(
                            amt, { amt = it.filter { c -> c.isDigit() || c == '-' } },
                            label = { Text("Summa") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                        Text("«Qo'shish» — balansga qo'shadi.\n«O'zgartirish» — balansni shu summaga tenglaydi.")
                    }
                },
                confirmButton = {
                    Row {
                        TextButton(onClick = {
                            amt.toLongOrNull()?.let { db.addBalance(s.id, it); tick++; sel = null; amt = "" }
                        }) { Text("Qo'shish") }
                        TextButton(onClick = {
                            amt.toLongOrNull()?.let { db.setBalance(s.id, it); tick++; sel = null; amt = "" }
                        }) { Text("O'zgartirish") }
                    }
                },
                dismissButton = { TextButton(onClick = { sel = null }) { Text("Bekor") } }
            )
        }

        Column(Modifier.fillMaxSize().padding(12.dp)) {
            OutlinedTextField(q, { q = it }, label = { Text("Qidirish (FIO)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFE3F2FD)), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("NFC qidiruv: kartani telefon orqasiga yaqinlashtiring", style = MaterialTheme.typography.bodyLarge)
                    if (nfcMsg.isNotEmpty()) Text(nfcMsg, color = Color(0xFFC62828))
                }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(list) { s ->
                    Card(modifier = Modifier.fillMaxWidth().clickable { sel = s; amt = "" }) {
                        Row(Modifier.padding(12.dp).fillMaxWidth()) {
                            Column(Modifier.weight(1f)) {
                                Text(s.fio, style = MaterialTheme.typography.titleMedium)
                                Text("${s.sinf}-sinf")
                            }
                            Text(som(s.balans), color = if (s.balans < 0) Color(0xFFC62828) else Color.Unspecified)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun DebtorsScreen() {
        val list = remember(tick) { db.debtors() }
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Text("Qarzdorlar: ${list.size} ta", style = MaterialTheme.typography.titleMedium)
            Text("Jami qarz: ${som(-list.sumOf { it.balans })}", style = MaterialTheme.typography.titleMedium, color = Color(0xFFC62828))
            Spacer(Modifier.height(8.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(list) { s ->
                    Card(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.fio, style = MaterialTheme.typography.titleMedium)
                                Text("${s.sinf}-sinf")
                                Text("Qarz boshlangan kun: " + (s.qarzSana?.let { fmtD(it) } ?: "—"))
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text("QARZ", style = MaterialTheme.typography.labelSmall, color = Color(0xFFC62828))
                                Text(som(-s.balans), style = MaterialTheme.typography.titleMedium, color = Color(0xFFC62828))
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun StatRow(label: String, value: String, color: Color = Color.Unspecified) {
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            Text(label, Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.titleMedium, color = color)
        }
    }

    @Composable
    private fun ReportScreen() {
        val ctx = LocalContext.current
        var msg by remember { mutableStateOf("") }
        val taps = remember(tick) { db.taps() }
        val studs = remember(tick) { db.students() }
        val today = fmtD(System.currentTimeMillis())
        val todayTaps = taps.filter { fmtD(it.vaqt) == today }
        val debtors = studs.filter { it.balans < 0 }
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Bugun ($today)", style = MaterialTheme.typography.titleMedium)
                    StatRow("Chiqqan o'quvchilar", "${todayTaps.map { it.kartaUid }.distinct().size} ta")
                    StatRow("Tushgan pul", som(todayTaps.sumOf { it.summa }))
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    Text("Hammasi", style = MaterialTheme.typography.titleMedium)
                    StatRow("Jami o'tishlar", "${taps.size} ta")
                    StatRow("Chiqqan o'quvchilar", "${taps.map { it.kartaUid }.distinct().size} ta")
                    StatRow("Jami tushgan pul", som(taps.sumOf { it.summa }))
                    StatRow("Balanslardagi pul", som(studs.filter { it.balans > 0 }.sumOf { it.balans }))
                    StatRow("Qarzdorlar", "${debtors.size} ta", Color(0xFFC62828))
                    StatRow("Jami qarz", som(-debtors.sumOf { it.balans }), Color(0xFFC62828))
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Har o'tishda fayl avtomatik yangilanadi: Android/data/uz.konduktir/files/konduktir_log.xlsx")
            Button(onClick = {
                msg = try { "Saqlandi: " + Xlsx.saveToDownloads(ctx, reportRows()) } catch (e: Exception) { "Xato: ${e.message}" }
            }) { Text("Excelga saqlash (Downloads)") }
            if (msg.isNotEmpty()) Text(msg)
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.weight(1f)) {
                items(taps.take(100)) { t ->
                    Text("${fmtD(t.vaqt)} ${fmtT(t.vaqt)} — ${t.fio} (${t.sinf}) ${t.kartaUid}")
                }
            }
        }
    }
}
