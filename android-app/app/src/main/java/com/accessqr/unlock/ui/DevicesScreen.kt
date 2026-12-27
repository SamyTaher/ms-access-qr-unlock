package com.accessqr.unlock.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.accessqr.unlock.data.PairedPc
import com.accessqr.unlock.network.LanClient
import com.accessqr.unlock.ui.theme.Blue500
import com.accessqr.unlock.ui.theme.Emerald400
import com.accessqr.unlock.ui.theme.Emerald500
import com.accessqr.unlock.ui.theme.Emerald950
import com.accessqr.unlock.ui.theme.Red500
import com.accessqr.unlock.ui.theme.Slate400
import com.accessqr.unlock.ui.theme.Slate50
import com.accessqr.unlock.ui.theme.Slate700
import com.accessqr.unlock.ui.theme.Slate800
import com.accessqr.unlock.ui.theme.Slate900
import kotlinx.coroutines.launch

@Composable
fun DevicesScreen(
    devices: List<PairedPc>,
    onRemoveDevice: (String) -> Unit,
    onGoToScanner: () -> Unit
) {
    var pendingDelete by remember { mutableStateOf<PairedPc?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Slate900)
            .padding(horizontal = 20.dp, vertical = 20.dp)
    ) {
        Text(
            text = "الأجهزة المربوطة",
            color = Slate50,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "كل جهاز هنا محفوظ بمفتاح مشفّر داخل Android Keystore ولا يُرسل أبداً عبر الشبكة.",
            color = Slate400,
            fontSize = 13.sp,
            lineHeight = 20.sp
        )
        Spacer(Modifier.height(20.dp))

        if (devices.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(22.dp))
                        .background(Slate800)
                        .border(1.dp, Slate700, RoundedCornerShape(22.dp))
                        .padding(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCode2,
                        contentDescription = null,
                        tint = Emerald400,
                        modifier = Modifier.size(56.dp)
                    )
                    Text(
                        text = "لا توجد أجهزة مربوطة بعد",
                        color = Slate50,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "افتح لوحة التحكم على الكمبيوتر أو شاشة ربط الموبايل في MS Access وامسح كود الربط مرة واحدة.",
                        color = Slate400,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 20.sp
                    )
                    Button(
                        onClick = onGoToScanner,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Emerald500,
                            contentColor = Emerald950
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.height(46.dp)
                    ) {
                        Text("اذهب لمسح كود الربط", fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(devices, key = { it.pcId }) { pc ->
                    DeviceCard(
                        pc = pc,
                        onDeleteClick = { pendingDelete = pc }
                    )
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = Slate800,
            title = { Text("حذف ربط الجهاز؟", color = Slate50, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "سيتم حذف المفتاح السري لجهاز «${target.pcLabel}» من الموبايل ولن تفتح البرنامج منه إلا بعد إعادة الربط.",
                    color = Slate400
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRemoveDevice(target.pcId)
                        pendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Red500)
                ) {
                    Text("حذف", color = Slate50, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("إلغاء", color = Slate400)
                }
            }
        )
    }
}

@Composable
private fun DeviceCard(
    pc: PairedPc,
    onDeleteClick: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var pingStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Slate800)
            .border(1.dp, Slate700, RoundedCornerShape(18.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Emerald500.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Computer,
                        contentDescription = null,
                        tint = Emerald400
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(pc.pcLabel, color = Slate50, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(pc.baseUrl, color = Slate400, fontSize = 12.sp)
                }
            }

            IconButton(onClick = onDeleteClick) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "حذف الجهاز",
                    tint = Red500
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Rounded.Person, contentDescription = null, tint = Blue500, modifier = Modifier.size(16.dp))
            Text("حساب Access: ${pc.username}", color = Slate50, fontSize = 13.sp)
        }

        if (!pc.lastLoginAt.isNullOrBlank()) {
            Text("آخر دخول: ${pc.lastLoginAt}", color = Slate400, fontSize = 12.sp)
        } else {
            Text("تاريخ الربط: ${pc.pairedAt}", color = Slate400, fontSize = 12.sp)
        }

        pingStatus?.let { (ok, msg) ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background((if (ok) Emerald500 else Red500).copy(alpha = 0.14f))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = msg,
                    color = if (ok) Emerald400 else Red500,
                    fontSize = 12.sp
                )
            }
        }

        OutlinedButton(
            onClick = {
                if (testing) return@OutlinedButton
                testing = true
                pingStatus = null
                scope.launch {
                    val res = LanClient.ping(pc.baseUrl)
                    pingStatus = res.ok to res.message
                    testing = false
                }
            },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (testing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = Emerald400
                )
                Spacer(Modifier.width(8.dp))
                Text("جاري فحص الشبكة...", color = Slate50)
            } else {
                Icon(
                    imageVector = Icons.Rounded.NetworkCheck,
                    contentDescription = null,
                    tint = Emerald400,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text("فحص الاتصال بالكمبيوتر", color = Slate50)
            }
        }
    }
}
