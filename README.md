# Remote Power

App Android para **ver o estado** de máquinas na rede e **ligar (Wake-on-LAN)**, **desligar** e **suspender** computadores Linux e Windows, tudo a partir do telemóvel.

[**⬇ Descarregar o APK**](https://github.com/rcsmota/Remote-power/releases/download/latest/RemotePower.apk) · Android 8.0 ou superior

> O APK é um build de debug gerado automaticamente a cada push. Para instalar, permita "instalar de fontes desconhecidas" no Android.

## Funcionalidades

- **Estado em tempo real:** indicador ligada/desligada, atualizado a cada 5 s.
- **Ligar:** envia o magic packet Wake-on-LAN por UDP broadcast.
- **Desligar e suspender:** executa o comando por SSH, com confirmação antes.
- **Linux e Windows:** cada máquina tem o seu SO e os comandos certos.
- **Descoberta de máquinas:** varre a rede e lista IP, nome e MAC.
- **MAC por SSH:** lê o MAC da interface diretamente da máquina.
- **Autenticação por palavra-passe ou chave SSH** (ed25519, RSA, ECDSA).
- **Guia dentro da app** (botão ⓘ): o que configurar em Linux, Windows e VPN, com comandos copiáveis.

## Como funciona

| Ação | Mecanismo |
|---|---|
| Estado | ICMP + ligação TCP às portas SSH, 445 e 3389. Qualquer resposta (incluindo "connection refused") conta como ligada. |
| Ligar | Magic packet (6×`FF` + 16×MAC) por UDP broadcast nas portas 9 e 7. |
| Desligar / Suspender | SSH (biblioteca [JSch, fork mwiede](https://github.com/mwiede/jsch)). |

Comandos executados na máquina:

| | Desligar | Suspender |
|---|---|---|
| **Linux** | `systemctl poweroff` | `systemctl suspend` |
| **Windows** | `shutdown /s /t 0` | `rundll32.exe powrprof.dll,SetSuspendState 0,1,0` |

No Linux, os comandos levam `sudo -S` (palavra-passe pelo stdin) quando "Usar sudo" está ativo.

### Descoberta de máquinas

O botão 🔍 varre a sub-rede Wi-Fi (até /22, 1022 hosts) por TCP nas portas 22, 445, 3389, 135, 80 e 443. O MAC vem de:

1. **NetBIOS (UDP 137):** responde em Windows e em Linux com Samba. Também dá o nome.
2. **Tabela ARP:** só em Android 9 ou anterior (as versões novas bloqueiam o acesso).
3. **SSH:** botão **Obter MAC por SSH** na ficha da máquina. Lê a interface que tem o IP descoberto, em Linux ou Windows.

O broadcast é calculado a partir da sub-rede. O SO é um palpite (porta 22 aberta → Linux; só 445/3389/135 → Windows) e pode ser corrigido na ficha.

## Configurar as máquinas

Resumo, o guia completo (com comandos para copiar) está no botão **ⓘ** da app.

**Linux**
- Servidor SSH ativo (`openssh-server`) e porta 22 aberta.
- WoL ativo na BIOS/UEFI e na placa de rede (`ethtool -s <interface> wol g`, tornado permanente via NetworkManager ou systemd-networkd).
- Desligar/suspender sem palavra-passe: regra em `/etc/sudoers.d/` limitada a `systemctl poweroff` e `systemctl suspend`, ou preencher a palavra-passe sudo na app.

**Windows**
- OpenSSH Server instalado e serviço `sshd` a correr.
- WoL ativo na BIOS/UEFI e na placa de rede ("Wake on Magic Packet").
- `powercfg /h off`: sem isto, "Suspender" hiberna, e o Arranque Rápido impede o WoL depois de desligar.
- Para chaves SSH de administradores: `C:\ProgramData\ssh\administrators_authorized_keys`.

**Chave SSH:** crie o par no PC (`ssh-keygen -t ed25519`), instale a pública na máquina (`ssh-copy-id`) e importe a privada na app, por ficheiro ou colando o texto.

## WoL por VPN

O Wake-on-LAN **normalmente não funciona por VPN**: o magic packet é um broadcast de camada 2 e as VPNs routed (WireGuard, Tailscale, OpenVPN em modo tun, IPsec) não o transportam. Por VPN continuam a funcionar o estado, o MAC por SSH, desligar e suspender. A descoberta só varre a rede onde o telemóvel está ligado.

Alternativas para acordar uma máquina à distância:
- Um dispositivo sempre ligado na LAN (Raspberry Pi, servidor, router com OpenWrt) que envie o pacote (`wakeonlan`, `etherwake`).
- Função WoL no router/firewall (OpenWrt, pfSense/OPNsense, UniFi).
- OpenVPN em modo TAP (bridge).
- Broadcast dirigido (raro, costuma estar desativado nos routers).

## Segurança

- Palavras-passe, chaves privadas e passphrases ficam guardadas **cifradas** com o Android Keystore (`EncryptedSharedPreferences`, AES-256). O backup do Android está desativado.
- **Chave do host SSH fixada no 1.º contacto (TOFU).** Se mudar, a ligação é recusada e a app avisa. Se a mudança for legítima, use "Repor chave SSH do host" na ficha.
- Não há servidor, nuvem nem telemetria: a app comunica só com as suas máquinas.
- Use uma chave SSH dedicada a esta app e, no Linux, uma regra `sudoers` restrita aos dois comandos necessários.

## Compilar

Requisitos: JDK 17 e Android SDK (compileSdk 34).

```bash
./gradlew assembleDebug
# APK em app/build/outputs/apk/debug/app-debug.apk
```

O workflow [`build.yml`](.github/workflows/build.yml) compila a cada push e publica o APK na Release `latest`.

## Estrutura

```
app/src/main/java/com/remotepower/
├── MainActivity.kt      # entrada; atualiza o estado a cada 5 s
├── MainViewModel.kt     # estado da UI, ações e descoberta
├── Machine.kt           # modelo (SO, autenticação, chave do host)
├── MachineStore.kt      # persistência cifrada
├── Net.kt               # Wake-on-LAN, teste de estado, SSH (exec, MAC)
├── Discovery.kt         # varrimento da sub-rede, NetBIOS, ARP
├── Ui.kt                # ecrãs e diálogos (Jetpack Compose)
└── Help.kt              # guia de configuração
```

Stack: Kotlin, Jetpack Compose (Material 3), Coroutines, JSch (mwiede), BouncyCastle (chaves ed25519 no Android).

## Limitações conhecidas

- WoL só dentro da mesma LAN (ver secção sobre VPN). Em Wi-Fi quase nunca funciona: use cabo na máquina a acordar.
- Acordar de suspensão por WoL depende do hardware e do driver.
- Máquinas com firewall que bloqueia todas as portas testadas não aparecem na descoberta, e só se descobre o que está ligado.
- IPv6 não suportado.
- O APK é de debug e o CI gera uma chave de debug nova em cada execução. Por isso o Android pode recusar instalar por cima da versão anterior: desinstale primeiro (perde as máquinas guardadas). Para atualizações normais seria preciso assinar com uma keystore fixa.
- Ainda sem testes automatizados.
