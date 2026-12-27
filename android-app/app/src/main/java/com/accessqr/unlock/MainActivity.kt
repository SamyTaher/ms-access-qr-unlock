package com.accessqr.unlock

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.compose.setContent
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.accessqr.unlock.data.DeviceStore
import com.accessqr.unlock.data.PairedPc
import com.accessqr.unlock.data.QrPayload
import com.accessqr.unlock.data.QrPayloadParser
import com.accessqr.unlock.network.LanClient
import com.accessqr.unlock.ui.DevicesScreen
import com.accessqr.unlock.ui.ScannerScreen
import com.accessqr.unlock.ui.theme.AccessQrTheme
import com.accessqr.unlock.ui.theme.Emerald400
import com.accessqr.unlock.ui.theme.Emerald500
import com.accessqr.unlock.ui.theme.Emerald950
import com.accessqr.unlock.ui.theme.Red500
import com.accessqr.unlock.ui.theme.Slate400
import com.accessqr.unlock.ui.theme.Slate50
import com.accessqr.unlock.ui.theme.Slate700
import com.accessqr.unlock.ui.theme.Slate800
import com.accessqr.unlock.ui.theme.Slate900
import com.accessqr.unlock.ui.theme.Slate950
import kotlinx.coroutines.launch

private sealed class ScanDialogState {
    data object Hidden : ScanDialogState()
    data class Loading(val text: String) : ScanDialogState()
    data class Success(val title: String, val message: String) : ScanDialogState()
    data class Error(val title: String, val message: String) : ScanDialogState()
}

class MainActivity : FragmentActivity() {
    private lateinit var deviceStore: DeviceStore
    private var scanState by mutableStateOf<ScanDialogState>(ScanDialogState.Hidden)
    private var pairedDevices by mutableStateOf<List<PairedPc>>(emptyList())
    private var isProcessing by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deviceStore = DeviceStore(this)
        pairedDevices = deviceStore.getAll()

        setContent {
            AccessQrTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    var selectedTab by remember { mutableIntStateOf(0) }

                    Scaffold(
                        containerColor = Slate900,
                        bottomBar = {
                            NavigationBar(containerColor = Slate950) {
                                NavigationBarItem(
                                    selected = selectedTab == 0,
                                    onClick = { selectedTab = 0 },
                                    icon = { Icon(Icons.Rounded.QrCodeScanner, contentDescription = null) },
                                    label = { Text("مسح QR") },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = Emerald950,
                                        selectedTextColor = Emerald400,
                                        indicatorColor = Emerald500,
                                        unselectedIconColor = Slate400,
                                        unselectedTextColor = Slate400
                                    )
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 1,
                                    onClick = {
                                        pairedDevices = deviceStore.getAll()
                                        selectedTab = 1
                                    },
                                    icon = { Icon(Icons.Rounded.Devices, contentDescription = null) },
                                    label = { Text("الأجهزة (${pairedDevices.size})") },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = Emerald950,
                                        selectedTextColor = Emerald400,
                                        indicatorColor = Emerald500,
                                        unselectedIconColor = Slate400,
                                        unselectedTextColor = Slate400
                                    )
                                )
                            }
                        }
                    ) { innerPadding ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                        ) {
                            when (selectedTab) {
                                0 -> ScannerScreen(
                                    pairedCount = pairedDevices.size,
                                    isScannerPaused = isProcessing || scanState !is ScanDialogState.Hidden,
                                    onQrScanned = { raw -> handleQrScanned(raw) }
                                )
                                1 -> DevicesScreen(
                                    devices = pairedDevices,
                                    onRemoveDevice = { pcId ->
                                        deviceStore.remove(pcId)
                                        pairedDevices = deviceStore.getAll()
                                    },
                                    onGoToScanner = { selectedTab = 0 }
                                )
                            }

                            if (scanState !is ScanDialogState.Hidden) {
                                ScanResultOverlay(
                                    state = scanState,
                                    onDismiss = {
                                        scanState = ScanDialogState.Hidden
                                        isProcessing = false
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun handleQrScanned(rawText: String) {
        if (isProcessing || scanState !is ScanDialogState.Hidden) return
        isProcessing = true
        vibrateShort()

        when (val payload = QrPayloadParser.parse(rawText)) {
            is QrPayload.Invalid -> {
                scanState = ScanDialogState.Error("كود غير صالح", payload.reason)
            }

            is QrPayload.Pair -> {
                if (!LanClient.isAllowedLanUrl(payload.baseUrl)) {
                    scanState = ScanDialogState.Error(
                        "شبكة غير مسموحة",
                        "يجب أن يكون الكمبيوتر على نفس الشبكة المحلية (LAN)."
                    )
                    return
                }
                val nowSec = System.currentTimeMillis() / 1000L
                if (payload.expiresAtSec > 0 && nowSec > payload.expiresAtSec + 15) {
                    scanState = ScanDialogState.Error(
                        "انتهت الصلاحية",
                        "كود الربط انتهى وقته. ولّد كود ربط جديد من الكمبيوتر."
                    )
                    return
                }
                promptBiometric(
                    title = "تأكيد ربط الموبايل",
                    subtitle = "ربط بحساب (${payload.username}) على جهاز ${payload.pcLabel}",
                    onAuthenticated = { executePairing(payload) },
                    onCanceledOrError = { errMsg ->
                        scanState = ScanDialogState.Error("تم إلغاء الربط", errMsg)
                    }
                )
            }

            is QrPayload.Login -> {
                if (!LanClient.isAllowedLanUrl(payload.baseUrl)) {
                    scanState = ScanDialogState.Error(
                        "شبكة غير مسموحة",
                        "يجب أن يكون الكمبيوتر على نفس الشبكة المحلية (LAN)."
                    )
                    return
                }
                val pairedPc = deviceStore.findByPcId(payload.pcId)
                if (pairedPc == null) {
                    scanState = ScanDialogState.Error(
                        "الجهاز غير مربوط",
                        "اربط هذا الموبايل بالكمبيوتر مرة واحدة أولاً من لوحة التحكم أو شاشة ربط الموبايل في MS Access."
                    )
                    return
                }
                val nowSec = System.currentTimeMillis() / 1000L
                if (payload.expiresAtSec > 0 && nowSec > payload.expiresAtSec + 10) {
                    scanState = ScanDialogState.Error(
                        "انتهت صلاحية الـ QR",
                        "امسح الكود العشوائي الجديد الظاهر على شاشة MS Access."
                    )
                    return
                }
                promptBiometric(
                    title = "تأكيد فتح MS Access",
                    subtitle = "الدخول بحساب (${pairedPc.username}) على ${pairedPc.pcLabel}",
                    onAuthenticated = { executeLoginApproval(payload, pairedPc) },
                    onCanceledOrError = { errMsg ->
                        scanState = ScanDialogState.Error("تم إلغاء الدخول", errMsg)
                    }
                )
            }
        }
    }

    private fun executePairing(payload: QrPayload.Pair) {
        scanState = ScanDialogState.Loading("جاري ربط الموبايل وتأمين المفتاح...")
        lifecycleScope.launch {
            val result = LanClient.completePair(payload)
            if (result.ok) {
                val newPc = PairedPc(
                    pcId = payload.pcId,
                    pcLabel = result.pcLabel ?: payload.pcLabel,
                    baseUrl = payload.baseUrl,
                    deviceId = payload.deviceId,
                    username = result.username ?: payload.username,
                    secretHex = payload.secretHex,
                    pairedAt = DeviceStore.nowFormatted(),
                    lastLoginAt = null
                )
                deviceStore.saveOrUpdate(newPc)
                pairedDevices = deviceStore.getAll()
                vibrateSuccess()
                scanState = ScanDialogState.Success(
                    title = "تم الربط بنجاح!",
                    message = "تقدر الآن تمسح أي QR عشوائي من MS Access لفتح البرنامج فوراً بحساب (${newPc.username})."
                )
            } else {
                scanState = ScanDialogState.Error("فشل الربط", result.message)
            }
        }
    }

    private fun executeLoginApproval(payload: QrPayload.Login, pc: PairedPc) {
        scanState = ScanDialogState.Loading("جاري فتح البرنامج على الكمبيوتر...")
        lifecycleScope.launch {
            val result = LanClient.approveLogin(payload, pc)
            if (result.ok) {
                deviceStore.updateLastLogin(pc.pcId, payload.baseUrl)
                pairedDevices = deviceStore.getAll()
                vibrateSuccess()
                scanState = ScanDialogState.Success(
                    title = "تم فتح MS Access!",
                    message = result.message
                )
            } else {
                scanState = ScanDialogState.Error("لم يتم الفتح", result.message)
            }
        }
    }

    private fun promptBiometric(
        title: String,
        subtitle: String,
        onAuthenticated: () -> Unit,
        onCanceledOrError: (String) -> Unit
    ) {
        val biometricManager = BiometricManager.from(this)
        val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }

        val canAuth = biometricManager.canAuthenticate(authenticators)
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            // Device has no lock screen / biometric enrolled — ask user clearly to enable screen lock
            onCanceledOrError("لا توجد بصمة أو قفل شاشة مفعّل على الهاتف. فعّل البصمة أو الرقم السري من إعدادات الأندرويد للحماية.")
            return
        }

        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    onAuthenticated()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    onCanceledOrError(errString.toString())
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                    // Keep prompt open for retry
                }
            }
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(authenticators)
            .build()

        prompt.authenticate(promptInfo)
    }

    private fun vibrateShort() {
        val vib = getVibrator() ?: return
        vib.vibrate(VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private fun vibrateSuccess() {
        val vib = getVibrator() ?: return
        vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 55, 60, 90), -1))
    }

    @Suppress("DEPRECATION")
    private fun getVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }
}

@Composable
private fun ScanResultOverlay(
    state: ScanDialogState,
    onDismiss: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Slate950.copy(alpha = 0.78f))
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Slate800)
                .border(1.dp, Slate700, RoundedCornerShape(24.dp))
                .padding(26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when (state) {
                is ScanDialogState.Loading -> {
                    CircularProgressIndicator(
                        color = Emerald400,
                        modifier = Modifier.size(48.dp),
                        strokeWidth = 4.dp
                    )
                    Text(
                        text = state.text,
                        color = Slate50,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                }

                is ScanDialogState.Success -> {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(Emerald500.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = Emerald400,
                            modifier = Modifier.size(42.dp)
                        )
                    }
                    Text(
                        text = state.title,
                        color = Slate50,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = state.message,
                        color = Slate400,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 22.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Emerald500,
                            contentColor = Emerald950
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().height(50.dp)
                    ) {
                        Text("تمام — مسح جديد", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }

                is ScanDialogState.Error -> {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(Red500.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = Red500,
                            modifier = Modifier.size(42.dp)
                        )
                    }
                    Text(
                        text = state.title,
                        color = Slate50,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = state.message,
                        color = Slate400,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 22.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Slate700,
                            contentColor = Slate50
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().height(50.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("حاول مرة أخرى", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                    }
                }

                ScanDialogState.Hidden -> Unit
            }
        }
    }
}
