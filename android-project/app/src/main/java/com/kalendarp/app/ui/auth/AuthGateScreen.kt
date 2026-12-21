package com.kalendarp.app.ui.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.kalendarp.app.security.BiometricAuthManager
import com.kalendarp.app.security.DeviceIntegrityReport
import com.kalendarp.app.security.PinHasher
import com.kalendarp.app.security.SecurityConfigStore

/**
 * Security gate protected by FLAG_SECURE.
 * - First run: sets up a PBKDF2-SHA256 hashed 6-8 digit PIN.
 * - Returning user: launches Android BiometricPrompt first (if enabled & hardware enrolled),
 *   then requests Security PIN as additional verification according to user configuration.
 *   Legacy 4-5 digit PINs continue to authenticate and receive a soft upgrade prompt inside.
 */
@Composable
fun AuthGateScreen(
    activity: FragmentActivity,
    securityConfigStore: SecurityConfigStore,
    biometricAuthManager: BiometricAuthManager,
    deviceIntegrityReport: DeviceIntegrityReport,
    onAuthenticated: () -> Unit,
    onCancel: () -> Unit
) {
    val isFirstSetup = remember { !securityConfigStore.isPinConfigured() }
    val biometricReady = remember {
        securityConfigStore.isBiometricEnabled() && biometricAuthManager.isBiometricAvailable()
    }
    val requirePinAfterBiometric = remember { securityConfigStore.isPinRequiredAfterBiometric() }

    var biometricVerified by remember { mutableStateOf(!biometricReady || isFirstSetup) }
    var pinInput by remember { mutableStateOf("") }
    var confirmPinInput by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun triggerBiometric() {
        biometricAuthManager.authenticate(
            activity = activity,
            negativeButtonText = if (requirePinAfterBiometric) "Batal" else "Guna PIN Sahaja",
            onSuccess = {
                biometricVerified = true
                errorMessage = null
                if (!requirePinAfterBiometric) {
                    onAuthenticated()
                }
            },
            onError = { msg ->
                errorMessage = msg
            }
        )
    }

    LaunchedEffect(Unit) {
        if (!isFirstSetup && biometricReady) {
            triggerBiometric()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (deviceIntegrityReport.isCompromised) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFFFF4E5))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.WarningAmber,
                        contentDescription = null,
                        tint = Color(0xFFB45309)
                    )
                    Text(
                        text = "Amaran Keselamatan Peranti (Root / Bootloader)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF92400E)
                    )
                }
                Text(
                    text = "Peranti ini mungkin di-root atau mempunyai bootloader terbuka (${deviceIntegrityReport.signals.firstOrNull().orEmpty()}). Akses masih dibenarkan untuk ujian, tetapi perlindungan sandbox boleh dilemahkan oleh aplikasi berkuasa root.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF78350F)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        Icon(
            imageVector = if (!biometricVerified) Icons.Default.Fingerprint else Icons.Default.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = when {
                isFirstSetup -> "Tetapkan PIN Private Space"
                !biometricVerified -> "Pengesahan Cap Jari"
                else -> "Masukkan PIN Keselamatan"
            },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = when {
                isFirstSetup -> "Cipta PIN 6 hingga 8 digit. Disimpan sebagai hash PBKDF2-SHA256 tersulit dalam Android Keystore."
                !biometricVerified -> "Sahkan cap jari terlebih dahulu sebelum membuka Private Space KALENDAR P."
                else -> if (biometricReady && requirePinAfterBiometric) {
                    "Cap jari disahkan. Masukkan PIN sebagai pengesahan tambahan."
                } else {
                    "Masukkan PIN anda untuk menyahsulit Private Space."
                }
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(24.dp))

        if (!isFirstSetup && !biometricVerified) {
            Button(
                onClick = { triggerBiometric() },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Imbas Cap Jari")
            }
            if (!requirePinAfterBiometric) {
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { biometricVerified = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Guna PIN Sahaja")
                }
            } else if (errorMessage != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = errorMessage!!,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        } else {
            OutlinedTextField(
                value = pinInput,
                onValueChange = { value ->
                    if (value.all { it.isDigit() } && value.length <= PinHasher.MAX_PIN_LENGTH) {
                        pinInput = value
                        errorMessage = null
                    }
                },
                label = {
                    Text(
                        if (isFirstSetup) {
                            "PIN Keselamatan (6-8 digit)"
                        } else {
                            "PIN Keselamatan"
                        }
                    )
                },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            if (isFirstSetup) {
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = confirmPinInput,
                    onValueChange = { value ->
                        if (value.all { it.isDigit() } && value.length <= PinHasher.MAX_PIN_LENGTH) {
                            confirmPinInput = value
                            errorMessage = null
                        }
                    },
                    label = { Text("Sahkan PIN Keselamatan") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (errorMessage != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = errorMessage!!,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            Button(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val lockout = securityConfigStore.getRemainingLockoutSeconds()
                    if (lockout > 0) {
                        errorMessage = "Terlalu banyak percubaan gagal. Cuba lagi dalam ${lockout}s."
                        return@Button
                    }

                    if (isFirstSetup) {
                        if (pinInput.length < PinHasher.MIN_NEW_PIN_LENGTH) {
                            errorMessage = "PIN baharu mesti antara ${PinHasher.MIN_NEW_PIN_LENGTH} hingga ${PinHasher.MAX_PIN_LENGTH} digit."
                        } else if (pinInput != confirmPinInput) {
                            errorMessage = "PIN pengesahan tidak sepadan."
                        } else {
                            val chars = pinInput.toCharArray()
                            securityConfigStore.savePin(chars)
                            chars.fill('\u0000')
                            onAuthenticated()
                        }
                    } else {
                        if (pinInput.length < PinHasher.MIN_LEGACY_PIN_LENGTH) {
                            errorMessage = "Sila masukkan PIN anda."
                            return@Button
                        }
                        val chars = pinInput.toCharArray()
                        val valid = securityConfigStore.verifyPin(chars)
                        chars.fill('\u0000')
                        if (valid) {
                            onAuthenticated()
                        } else {
                            pinInput = ""
                            errorMessage = "PIN tidak sah."
                        }
                    }
                }
            ) {
                Text(if (isFirstSetup) "Simpan PIN & Buka Private Space" else "Buka Private Space")
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.Center) {
            TextButton(onClick = onCancel) {
                Text("Kembali ke Kalendar")
            }
        }
    }
}
