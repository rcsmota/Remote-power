package com.remotepower

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private data class Step(val title: String, val text: String, val code: String? = null)

private val LINUX = listOf(
    Step(
        "1. Servidor SSH",
        "Necessário para obter o MAC, desligar e suspender. O serviço chama-se «ssh» no Debian/Ubuntu e «sshd» nas outras distribuições.",
        "# Debian/Ubuntu\nsudo apt install openssh-server\nsudo systemctl enable --now ssh\n\n# Fedora/Arch\nsudo dnf install openssh-server\nsudo systemctl enable --now sshd",
    ),
    Step(
        "2. Firewall (se estiver ativa)",
        "Abra a porta 22/TCP.",
        "sudo ufw allow 22/tcp",
    ),
    Step(
        "3. Wake-on-LAN na BIOS/UEFI",
        "Ative a opção «Wake on LAN», «Power On By PCI-E/PME» ou semelhante. Desative «ErP/EuP» se existir (corta a energia da placa de rede quando desligado).",
    ),
    Step(
        "4. Wake-on-LAN no sistema",
        "Descubra o nome da interface (ip link) e veja se «Wake-on» está em «g». Se não, ative.",
        "ip link\nsudo ethtool <interface> | grep Wake-on\nsudo ethtool -s <interface> wol g",
    ),
    Step(
        "5. Tornar o WoL permanente",
        "O comando anterior perde-se ao reiniciar. Com NetworkManager:",
        "nmcli connection show\nsudo nmcli connection modify \"<ligação>\" 802-3-ethernet.wake-on-lan magic",
    ),
    Step(
        "   …ou com systemd-networkd",
        "Crie /etc/systemd/network/50-wol.link (use o MAC da máquina):",
        "[Match]\nMACAddress=AA:BB:CC:DD:EE:FF\n\n[Link]\nWakeOnLan=magic",
    ),
    Step(
        "6. Desligar/suspender sem pedir palavra-passe",
        "Opção A: preencha «Palavra-passe» (ou «Palavra-passe sudo» com chave SSH) na app. " +
            "Opção B (recomendada): permitir só estes dois comandos sem palavra-passe. Substitua <utilizador>.",
        "echo \"<utilizador> ALL=(ALL) NOPASSWD: \$(command -v systemctl) poweroff, \$(command -v systemctl) suspend\" | sudo tee /etc/sudoers.d/remote-power\nsudo chmod 440 /etc/sudoers.d/remote-power\nsudo visudo -c",
    ),
    Step(
        "7. Autenticação por chave (opcional)",
        "No PC, crie uma chave só para esta app, instale a pública na máquina e importe a privada na app (ficheiro ou colar o texto).",
        "ssh-keygen -t ed25519 -f remote-power-key\nssh-copy-id -i remote-power-key.pub <utilizador>@<ip>",
    ),
    Step(
        "Notas",
        "• WoL em Wi-Fi quase nunca funciona: use cabo Ethernet.\n• Suspender: confirme que o PC acorda com um magic packet depois de suspenso (depende do hardware/driver).\n• Confirme o broadcast na ficha da máquina (ex.: 192.168.1.255).",
    ),
)

private val WINDOWS = listOf(
    Step(
        "1. Servidor OpenSSH",
        "PowerShell como Administrador. Necessário para obter o MAC, desligar e suspender.",
        "Add-WindowsCapability -Online -Name OpenSSH.Server~~~~0.0.1.0\nStart-Service sshd\nSet-Service -Name sshd -StartupType Automatic",
    ),
    Step(
        "2. Firewall",
        "Normalmente a regra é criada sozinha. Se não, crie-a:",
        "Get-NetFirewallRule -Name *ssh*\nNew-NetFirewallRule -Name sshd -DisplayName 'OpenSSH Server' -Enabled True -Direction Inbound -Protocol TCP -Action Allow -LocalPort 22",
    ),
    Step(
        "3. Conta de utilizador",
        "Use uma conta local com palavra-passe (ou a conta Microsoft com a respetiva palavra-passe). Contas sem palavra-passe não entram por SSH. Em Utilizador SSH use só o nome (ex.: joao).",
    ),
    Step(
        "4. Suspender de verdade (sem hibernar)",
        "Com a hibernação ativa, «Suspender» acaba por hibernar. Desligar a hibernação também desativa o Arranque Rápido, que impede o WoL depois de desligar.",
        "powercfg /h off\npowercfg /a",
    ),
    Step(
        "5. Wake-on-LAN na BIOS/UEFI",
        "Ative «Wake on LAN», «Power On By PCI-E» ou semelhante.",
    ),
    Step(
        "6. Wake-on-LAN na placa de rede",
        "Gestor de Dispositivos → Adaptadores de rede → a sua placa → separador Gestão de energia: marque «Permitir que este dispositivo ative o computador» e «Permitir apenas um pacote mágico…». No separador Avançadas, ative «Wake on Magic Packet». Em PowerShell:",
        "Get-NetAdapterPowerManagement\nSet-NetAdapterPowerManagement -Name \"Ethernet\" -WakeOnMagicPacket Enabled",
    ),
    Step(
        "7. Autenticação por chave (opcional)",
        "Administradores usam um ficheiro especial. Substitua <chave pública> pelo conteúdo do .pub:",
        "Add-Content -Force -Path \$env:ProgramData\\ssh\\administrators_authorized_keys -Value '<chave pública>'\nicacls.exe \$env:ProgramData\\ssh\\administrators_authorized_keys /inheritance:r /grant \"SYSTEM:F\" /grant \"Administrators:F\"",
    ),
    Step(
        "   Utilizador normal (não administrador)",
        "A chave pública vai para o perfil do utilizador:",
        "mkdir \$env:USERPROFILE\\.ssh\nAdd-Content -Path \$env:USERPROFILE\\.ssh\\authorized_keys -Value '<chave pública>'",
    ),
    Step(
        "Notas",
        "• Ponha a rede como «Privada» para o Windows aceitar ligações da LAN.\n• WoL em Wi-Fi quase nunca funciona: use cabo Ethernet.\n• Depois de suspenso/desligado o PC não responde a SSH — só a WoL o acorda.",
    ),
)

private val NETWORK = listOf(
    Step(
        "O que funciona em cada situação",
        "• Na mesma rede (Wi-Fi/LAN): tudo funciona — estado, WoL, desligar, suspender e descoberta.\n" +
            "• Por VPN: estado, MAC por SSH, desligar e suspender funcionam (é tráfego normal routed). " +
            "A descoberta só varre a rede onde o telemóvel está ligado, por isso adicione as máquinas à mão. " +
            "O WoL normalmente NÃO funciona.",
    ),
    Step(
        "Porque é que o WoL falha por VPN",
        "O magic packet é um broadcast de camada 2 (só circula dentro da LAN). VPNs routed — WireGuard, Tailscale, OpenVPN em modo tun, IPsec — não transportam broadcast, por isso o pacote nunca chega à placa de rede da máquina.",
    ),
    Step(
        "Alternativas para acordar por VPN",
        "1. Um dispositivo sempre ligado na LAN (Raspberry Pi, servidor, router com OpenWrt) que envia o pacote. Liga-se a ele por VPN+SSH e corre, por exemplo:\n" +
            "2. Router/firewall com função WoL (OpenWrt: etherwake; pfSense/OPNsense: Services → Wake-on-LAN; UniFi).\n" +
            "3. Broadcast dirigido: pôr na ficha da máquina o broadcast da LAN remota (ex.: 192.168.1.255). Só funciona se o router encaminhar broadcasts dirigidos, o que costuma estar desativado.\n" +
            "4. OpenVPN em modo TAP (bridge), que já transporta broadcast.",
        "# no dispositivo sempre ligado\nsudo apt install wakeonlan\nwakeonlan AA:BB:CC:DD:EE:FF\n# ou\nsudo etherwake -i <interface> AA:BB:CC:DD:EE:FF",
    ),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpDialog(onDismiss: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    val titles = listOf("Linux", "Windows", "Rede / VPN")
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column {
                TopAppBar(
                    title = { Text("O que configurar") },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Fechar") } },
                )
                TabRow(selectedTabIndex = tab) {
                    titles.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
                }
                val steps = when (tab) { 0 -> LINUX; 1 -> WINDOWS; else -> NETWORK }
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    steps.forEach { StepView(it) }
                }
            }
        }
    }
}

@Composable
private fun StepView(s: Step) {
    val clipboard = LocalClipboardManager.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(s.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(s.text, style = MaterialTheme.typography.bodyMedium)
        s.code?.let { code ->
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp)) {
                Column(Modifier.padding(10.dp)) {
                    SelectionContainer {
                        Text(code, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                    TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) { Text("Copiar") }
                }
            }
        }
    }
}
