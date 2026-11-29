# Remote Power

App Android (Kotlin + Jetpack Compose) para ver o estado de máquinas na LAN e **ligar (Wake-on-LAN)**, **desligar** e **suspender** (via SSH). Funciona para Linux e Windows.

## Como funciona
- **Estado:** ICMP ping + TCP na porta SSH/445/3389 (qualquer resposta = ligada). Atualiza a cada 5 s.
- **Ligar:** magic packet UDP broadcast (portas 9 e 7).
- **Desligar / Suspender:** SSH com palavra-passe.
  - Linux: `systemctl poweroff|suspend` (com `sudo -S` se ativado).
  - Windows: `shutdown /s /t 0` e `rundll32 powrprof.dll,SetSuspendState 0,1,0`.
- Credenciais guardadas cifradas (Android Keystore). Chave do host SSH fixada no 1.º contacto (TOFU); se mudar, a ligação é recusada.

## Descoberta de máquinas
O botão 🔍 varre a sub-rede Wi-Fi (até /22) por TCP (22, 445, 3389, 135, 80, 443) e lista IP, nome e MAC. O MAC vem de: NetBIOS/UDP 137 (Windows e Samba), tabela ARP (só Android ≤ 9; as versões novas bloqueiam) ou, se faltar, do botão **Obter MAC por SSH** na ficha da máquina (lê a interface com esse IP em Linux ou Windows). O broadcast é calculado pela sub-rede. Máquinas com firewall que bloqueia tudo não aparecem.

## Guia na app e WoL por VPN
O botão ⓘ mostra o que configurar em Linux e Windows (com comandos copiáveis) e uma aba Rede/VPN. Resumo: por VPN routed (WireGuard, Tailscale, OpenVPN tun) o estado, SSH, desligar e suspender funcionam, mas o **WoL não**, porque o magic packet é um broadcast de camada 2. Alternativas: dispositivo sempre ligado na LAN que envia o pacote, WoL no router/firewall, broadcast dirigido (raro) ou OpenVPN em modo TAP.

## Compilar
`./gradlew assembleDebug` (precisa de Android SDK) ou use o workflow *Build APK* no GitHub Actions. APK em `app/build/outputs/apk/debug/`.

## Pré-requisitos nas máquinas
**Wake-on-LAN (ambos):** ativar WoL na BIOS/UEFI e na placa de rede.
- Linux: `sudo ethtool -s <iface> wol g` (tornar persistente via NetworkManager/systemd-networkd).
- Windows: Gestor de dispositivos → placa de rede → Gestão de energia → *Permitir que este dispositivo ative o computador* + *Apenas magic packet*; desativar *Arranque rápido*.
- O MAC e o broadcast da sub-rede (ex.: `192.168.1.255`) são configurados na app. WoL só funciona na mesma LAN (a partir de fora, use VPN para a LAN).

**Linux:** `openssh-server` ativo. O utilizador precisa de sudo sem TTY; opcionalmente permita só estes comandos sem password em `/etc/sudoers.d/`:
`user ALL=(ALL) NOPASSWD: /usr/bin/systemctl poweroff, /usr/bin/systemctl suspend`

**Windows:** instalar *OpenSSH Server* (Definições → Aplicações → Funcionalidades opcionais) e iniciar o serviço `sshd`. Para *Suspender* a sério (e não hibernar) execute como admin `powercfg -h off`. O Windows suspenso/desligado não responde a SSH; para ligar use WoL.

## Limitações
- Suspender: WoL a partir de suspensão depende do hardware/driver.
- Chave SSH: importe a chave **privada** (OpenSSH/PEM, ed25519/rsa/ecdsa; sem passphrase ou com passphrase) por ficheiro ou colando o texto. A chave fica cifrada no Keystore. Gere o par no PC (`ssh-keygen -t ed25519`) e instale a pública na máquina (`ssh-copy-id`). No Windows, para utilizadores administradores a pública vai em `C:\ProgramData\ssh\administrators_authorized_keys`.
- Não compilado/testado em dispositivo neste ambiente — validar no primeiro build.
