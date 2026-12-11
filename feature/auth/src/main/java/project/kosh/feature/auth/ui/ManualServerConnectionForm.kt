package project.kosh.feature.auth.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import project.kosh.core.network.ServerConfig

/**
 * Manual server host, port, and TLS toggle inputs with one-tap network presets.
 */
@Composable
internal fun ManualConnectionForm(
    hostInput: String,
    portInput: String,
    tlsInput: Boolean,
    isHostValid: Boolean,
    isPortValid: Boolean,
    onHostChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onTlsChange: (Boolean) -> Unit,
    onSelectPreset: (host: String, port: Int) -> Unit,
    onSubmitManualConnect: () -> Unit
) {
    Text(
        text = "Manual parameters",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(12.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PresetHostChip("kosh.local", Modifier.weight(1f)) {
            onSelectPreset(ServerConfig.HOST_MDNS, ServerConfig.PORT_DEV)
        }
        PresetHostChip("192.168.1.5", Modifier.weight(1f)) {
            onSelectPreset(ServerConfig.HOST_LAN_DEFAULT, ServerConfig.PORT_DEV)
        }
        PresetHostChip("Localhost", Modifier.weight(1f)) {
            onSelectPreset(ServerConfig.HOST_LOCALHOST, ServerConfig.PORT_DEV)
        }
    }
    Spacer(Modifier.height(16.dp))
    OutlinedTextField(
        value = hostInput,
        onValueChange = onHostChange,
        label = { Text("Server host or IP") },
        placeholder = { Text("e.g. kosh.local or 192.168.1.5") },
        isError = !isHostValid,
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    )
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = portInput,
        onValueChange = onPortChange,
        label = { Text("Port") },
        placeholder = { Text("23342") },
        isError = !isPortValid,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Done
        ),
        keyboardActions = KeyboardActions(onDone = { onSubmitManualConnect() }),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    )
    Spacer(Modifier.height(12.dp))
    TlsToggleRow(tlsInput = tlsInput, onTlsChange = onTlsChange)
}

@Composable
private fun TlsToggleRow(tlsInput: Boolean, onTlsChange: (Boolean) -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Use TLS (HTTPS)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = if (tlsInput) "Encrypted connection" else "Plaintext HTTP",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = tlsInput, onCheckedChange = onTlsChange)
        }
    }
}

@Composable
private fun PresetHostChip(label: String, modifier: Modifier, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.height(40.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Preview(showBackground = true)
@Composable
private fun ManualConnectionFormPreview() {
    MaterialTheme {
        Column(modifier = Modifier.padding(16.dp)) {
            ManualConnectionForm(
                hostInput = "kosh.local",
                portInput = "23342",
                tlsInput = true,
                isHostValid = true,
                isPortValid = true,
                onHostChange = {},
                onPortChange = {},
                onTlsChange = {},
                onSelectPreset = { _, _ -> },
                onSubmitManualConnect = {}
            )
        }
    }
}
