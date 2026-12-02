package com.remotepower

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemotePowerApp(vm: MainViewModel) {
    MaterialTheme(colorScheme = if (androidx.compose.foundation.isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
        val snack = remember { SnackbarHostState() }
        var editing by remember { mutableStateOf<Machine?>(null) }
        var discovering by remember { mutableStateOf(false) }
        var showHelp by remember { mutableStateOf(false) }
        var confirm by remember { mutableStateOf<Pair<Machine, PowerAction>?>(null) }

        LaunchedEffect(Unit) { vm.messages.collect { snack.showSnackbar(it) } }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Remote Power") },
                    actions = {
                        IconButton(onClick = { showHelp = true }) { Icon(Icons.Default.Info, "O que configurar") }
                        IconButton(onClick = { discovering = true; vm.startDiscovery() }) {
                            Icon(Icons.Default.Search, "Descobrir máquinas")
                        }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snack) },
            floatingActionButton = {
                FloatingActionButton(onClick = { editing = Machine() }) { Icon(Icons.Default.Add, "Adicionar") }
            },
        ) { pad ->
            if (vm.machines.isEmpty()) {
                Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Sem máquinas. Toque em + para adicionar.")
                }
            } else {
                LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(vm.machines, key = { it.id }) { m ->
                        MachineCard(
                            m, vm.status[m.id] ?: Status.UNKNOWN, vm.busy[m.id] == true,
                            onEdit = { editing = m },
                            onWake = { vm.wake(m) },
                            onSuspend = { confirm = m to PowerAction.SUSPEND },
                            onShutdown = { confirm = m to PowerAction.SHUTDOWN },
                        )
                    }
                }
            }
        }

        if (showHelp) HelpDialog(onDismiss = { showHelp = false })

        if (discovering) {
            DiscoveryDialog(
                vm,
                onDismiss = { vm.stopDiscovery(); discovering = false },
                onPick = { f ->
                    vm.stopDiscovery(); discovering = false
                    editing = Machine(
                        name = f.hostname?.substringBefore('.') ?: f.ip,
                        host = f.ip,
                        mac = f.mac ?: "",
                        broadcast = vm.subnet?.broadcast ?: "255.255.255.255",
                        os = f.os,
                        useSudo = f.os == OsType.LINUX,
                    )
                },
            )
        }

        editing?.let { m ->
            EditDialog(
                m, isNew = vm.machines.none { it.id == m.id },
                onDismiss = { editing = null },
                onSave = { vm.upsert(it); editing = null },
                onDelete = { vm.delete(m); editing = null },
            )
        }
        confirm?.let { (m, a) ->
            val what = if (a == PowerAction.SHUTDOWN) "desligar" else "suspender"
            AlertDialog(
                onDismissRequest = { confirm = null },
                title = { Text("Confirmar") },
                text = { Text("Deseja $what ${m.name}?") },
                confirmButton = { TextButton(onClick = { vm.power(m, a); confirm = null }) { Text("Sim") } },
                dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancelar") } },
            )
        }
    }
}

@Composable
private fun MachineCard(
    m: Machine, status: Status, busy: Boolean,
    onEdit: () -> Unit, onWake: () -> Unit, onSuspend: () -> Unit, onShutdown: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(14.dp).clip(CircleShape).background(
                        when (status) {
                            Status.ON -> Color(0xFF2E7D32)
                            Status.OFF -> Color(0xFFC62828)
                            Status.UNKNOWN -> Color.Gray
                        },
                    ),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(m.name.ifBlank { m.host }, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${m.host} · ${m.os.name.lowercase()} · " +
                            when (status) { Status.ON -> "ligada"; Status.OFF -> "desligada"; Status.UNKNOWN -> "a verificar…" },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, "Editar") }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onWake, enabled = !busy && status != Status.ON, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.PowerSettingsNew, null); Spacer(Modifier.width(4.dp)); Text("Ligar")
                }
                FilledTonalButton(onClick = onSuspend, enabled = !busy && status == Status.ON, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Bedtime, null); Spacer(Modifier.width(4.dp)); Text("Suspender")
                }
                FilledTonalButton(
                    onClick = onShutdown, enabled = !busy && status == Status.ON, modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                ) {
                    Icon(Icons.Default.PowerOff, null); Spacer(Modifier.width(4.dp)); Text("Desligar")
                }
            }
        }
    }
}

@Composable
private fun EditDialog(m: Machine, isNew: Boolean, onDismiss: () -> Unit, onSave: (Machine) -> Unit, onDelete: () -> Unit) {
    var d by remember { mutableStateOf(m) }
    val macOk = runCatching { Wol.parseMac(d.mac) }.isSuccess
    val scope = rememberCoroutineScope()
    var macMsg by remember { mutableStateOf<String?>(null) }
    var macBusy by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            runCatching {
                val txt = ctx.contentResolver.openInputStream(it)!!.use { s -> s.readBytes().decodeToString() }
                require("PRIVATE KEY" in txt) { "Ficheiro não parece uma chave privada" }
                d = d.copy(privateKey = txt)
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Nova máquina" else "Editar máquina") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(d.name, { d = d.copy(name = it) }, label = { Text("Nome") }, singleLine = true)
                OutlinedTextField(d.host, { d = d.copy(host = it.trim()) }, label = { Text("IP / hostname") }, singleLine = true)
                OutlinedTextField(
                    d.mac, { d = d.copy(mac = it) }, label = { Text("MAC (AA:BB:CC:DD:EE:FF)") },
                    singleLine = true, isError = d.mac.isNotEmpty() && !macOk,
                )
                OutlinedTextField(d.broadcast, { d = d.copy(broadcast = it.trim()) }, label = { Text("Broadcast (ex.: 192.168.1.255)") }, singleLine = true)
                OutlinedTextField(
                    d.wolPort.toString(), { d = d.copy(wolPort = it.toIntOrNull() ?: 9) }, label = { Text("Porta WoL (normalmente 9)") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OsType.entries.forEach { os ->
                        FilterChip(
                            selected = d.os == os,
                            onClick = { d = d.copy(os = os, useSudo = os == OsType.LINUX) },
                            label = { Text(os.name.lowercase().replaceFirstChar { it.uppercase() }) },
                        )
                    }
                }
                OutlinedTextField(
                    d.sshPort.toString(), { d = d.copy(sshPort = it.toIntOrNull() ?: 22) }, label = { Text("Porta SSH") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(d.user, { d = d.copy(user = it.trim()) }, label = { Text("Utilizador SSH") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(d.auth == AuthMode.PASSWORD, { d = d.copy(auth = AuthMode.PASSWORD) }, label = { Text("Palavra-passe") })
                    FilterChip(d.auth == AuthMode.KEY, { d = d.copy(auth = AuthMode.KEY) }, label = { Text("Chave SSH") })
                }
                if (d.auth == AuthMode.KEY) {
                    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) {
                        Text(if (d.privateKey.isBlank()) "Importar chave privada…" else "Chave carregada (substituir)")
                    }
                    OutlinedTextField(
                        d.privateKey, { d = d.copy(privateKey = it) }, label = { Text("…ou cole a chave privada") },
                        minLines = 3, maxLines = 5,
                    )
                    OutlinedTextField(
                        d.passphrase, { d = d.copy(passphrase = it) }, label = { Text("Passphrase da chave (se tiver)") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    )
                }
                OutlinedTextField(
                    d.password, { d = d.copy(password = it) },
                    label = { Text(if (d.auth == AuthMode.KEY) "Palavra-passe sudo (opcional)" else "Palavra-passe") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                )
                if (d.os == OsType.LINUX) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(d.useSudo, { d = d.copy(useSudo = it) }); Spacer(Modifier.width(8.dp)); Text("Usar sudo")
                    }
                }
                OutlinedButton(
                    enabled = !macBusy && d.host.isNotBlank() && d.user.isNotBlank() &&
                        (d.auth == AuthMode.PASSWORD && d.password.isNotEmpty() || d.privateKey.contains("PRIVATE KEY")),
                    onClick = {
                        macBusy = true; macMsg = "A ligar por SSH…"
                        scope.launch {
                            val r = Ssh.fetchMac(d)
                            d = d.copy(
                                mac = r.mac ?: d.mac,
                                os = r.os ?: d.os,
                                hostKey = d.hostKey ?: r.learnedHostKey,
                            )
                            macMsg = if (r.mac != null) "MAC obtido: ${r.mac}" else r.error
                            macBusy = false
                        }
                    },
                ) { Text("Obter MAC por SSH (preencha utilizador e credenciais)") }
                macMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (d.hostKey != null) {
                    TextButton(onClick = { d = d.copy(hostKey = null) }) { Text("Repor chave SSH do host") }
                }
                if (!isNew) TextButton(onClick = onDelete) { Text("Apagar máquina", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(d) }, enabled = d.host.isNotBlank() && macOk && (d.auth == AuthMode.PASSWORD || d.privateKey.contains("PRIVATE KEY"))) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun DiscoveryDialog(vm: MainViewModel, onDismiss: () -> Unit, onPick: (Found) -> Unit) {
    val known = vm.machines.map { it.host }.toSet()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Descobrir máquinas") },
        text = {
            Column {
                vm.subnet?.let { Text("Rede ${it.ip}/${it.prefix}", style = MaterialTheme.typography.bodySmall) }
                if (vm.scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                else Text("${vm.found.size} dispositivo(s) encontrado(s)", style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(vm.found, key = { it.ip }) { f ->
                        val added = f.ip in known
                        ListItem(
                            headlineContent = { Text(f.hostname ?: f.ip) },
                            supportingContent = {
                                Text(
                                    "${f.ip} · " + (f.mac ?: "MAC desconhecido") +
                                        " · " + f.os.name.lowercase() +
                                        (if (added) " · já adicionada" else ""),
                                )
                            },
                            modifier = Modifier.clickable(enabled = !added) { onPick(f) },
                        )
                    }
                }
                Text(
                    "Sem MAC? Escolha a máquina e use \"Obter MAC por SSH\".",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = { vm.startDiscovery() }, enabled = !vm.scanning) { Text("Procurar de novo") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}
