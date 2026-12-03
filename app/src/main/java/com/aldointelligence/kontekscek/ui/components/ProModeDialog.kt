package com.aldointelligence.kontekscek.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aldointelligence.kontekscek.ui.theme.LocalKonteksColors
import com.aldointelligence.kontekscek.ui.theme.PlusJakarta

/**
 * Penjelasan status Pro + kontrol lokal untuk mencoba mode gratis/Pro.
 * Pro hanya bisa diaktifkan jika server mengirim proFeatures=true di /health.
 */
@Composable
fun ProModeDialog(
    serverProFeatures: Boolean?,
    proModeEnabled: Boolean,
    onProModeChange: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalKonteksColors.current
    val proActive = serverProFeatures == true && proModeEnabled
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = { Text("Mode Pro", fontFamily = PlusJakarta, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextBadge(
                        label =
                            when {
                                serverProFeatures == null -> "Status belum terbaca"
                                proActive -> "Pro aktif"
                                else -> "Mode gratis"
                            },
                        tone =
                            when {
                                proActive -> Tone.SUCCESS
                                serverProFeatures == null -> Tone.NEUTRAL
                                else -> Tone.WARNING
                            },
                    )
                    Spacer(Modifier.width(2.dp))
                    Text(
                        if (proActive) "Brief & Cek Mendalam terbuka." else "Brief & Cek Mendalam terkunci.",
                        color = colors.inkSecondary,
                        fontFamily = PlusJakarta,
                        fontSize = 11.5.sp,
                    )
                }

                Text(
                    when (serverProFeatures) {
                        true ->
                            "Server mendukung fitur Pro. Kamu bisa mematikan switch untuk mencoba tampilan mode gratis."
                        false ->
                            "Server saat ini berjalan di mode gratis. Untuk demo, nyalakan ALLOW_PRO_FEATURES=true di backend lalu tekan Cek ulang."
                        null ->
                            "Status server belum terbaca. Pastikan backend hidup dan URL server benar, lalu tekan Cek ulang."
                    },
                    color = colors.inkSecondary,
                    fontFamily = PlusJakarta,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Gunakan fitur Pro",
                            color = colors.ink,
                            fontFamily = PlusJakarta,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "Berlaku di perangkat ini saja.",
                            color = colors.inkMuted,
                            fontFamily = PlusJakarta,
                            fontSize = 10.5.sp,
                        )
                    }
                    Switch(
                        checked = proActive,
                        enabled = serverProFeatures == true,
                        onCheckedChange = onProModeChange,
                    )
                }
                Spacer(Modifier.height(2.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = onRefresh) { Text("Cek ulang status") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Tutup") }
        },
    )
}
