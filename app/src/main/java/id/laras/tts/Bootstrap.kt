package id.laras.tts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed class Boot {
    data object Memeriksa : Boot()
    data class Mengunduh(val persen: Int, val nama: String, val mb: String) : Boot()
    data object Menyalakan : Boot()
    data object Siap : Boot()
    data class Gagal(val pesan: String) : Boot()
}

/**
 * Gerbang sebelum layar utama: pastikan model sudah ada dan engine menyala.
 * Unduhan model hanya sekali (164 MB); setelah itu aplikasi langsung siap.
 */
@Composable
fun LarasRoot() {
    val context = LocalContext.current
    var boot by remember { mutableStateOf<Boot>(Boot.Memeriksa) }
    var percobaan by remember { mutableStateOf(0) }

    LaunchedEffect(percobaan) {
        boot = Boot.Memeriksa
        try {
            withContext(Dispatchers.IO) {
                EngineAssets.siapkanRefBawaan(context)

                if (!EngineAssets.siap(context)) {
                    EngineAssets.unduh(context) { selesai, total, nama ->
                        val persen = if (total > 0) ((selesai * 100) / total).toInt() else 0
                        val mb = String.format("%.0f / %.0f MB", selesai / 1048576.0, total / 1048576.0)
                        boot = Boot.Mengunduh(persen, nama, mb)
                    }
                }

                // Mode F5 tidak memakai mesin lokal: jangan buang RAM untuk memuatnya.
                if (Prefs(context).engineMode == "f5") return@withContext

                boot = Boot.Menyalakan
                EngineProcess.pastikanHidup(context)
            }
            boot = Boot.Siap
        } catch (e: Exception) {
            boot = Boot.Gagal(e.message ?: e.javaClass.simpleName)
        }
    }

    when (val b = boot) {
        is Boot.Siap -> LarasApp()

        else -> Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().padding(28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Laras TTS", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Suara Indonesia, sepenuhnya di HP",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(28.dp))

                when (b) {
                    is Boot.Memeriksa -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Spacer(Modifier.height(12.dp))
                        Text("Memeriksa model…", textAlign = TextAlign.Center)
                    }

                    is Boot.Mengunduh -> {
                        LinearProgressIndicator(
                            progress = { b.persen / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("Mengunduh model ${b.persen}%", style = MaterialTheme.typography.titleMedium)
                        Text(
                            b.mb + if (b.nama.isNotBlank()) " · ${b.nama}" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Sekali saja. Setelah ini aplikasi bisa dipakai tanpa internet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }

                    is Boot.Menyalakan -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Spacer(Modifier.height(12.dp))
                        Text("Menyalakan mesin suara…", textAlign = TextAlign.Center)
                        Text(
                            "Memuat model ke memori, sekitar 5–15 detik.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }

                    is Boot.Gagal -> {
                        Text("Gagal menyiapkan mesin", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            b.pesan,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(16.dp))
                        TextButton(onClick = { percobaan++ }) { Text("Coba lagi") }
                    }

                    Boot.Siap -> Unit
                }
            }
        }
    }
}
