# 📱 TabSSH — Modern SSH Client for Android

A beautiful, modern, open-source SSH client for Android with true browser-style tabs,
enterprise security, hypervisor management, and cloud provider integration. Android is
the reference implementation of the TabSSH ecosystem: [TabSSH Desktop](https://github.com/tabssh/desktop)
(Windows/macOS/Linux/BSD) and [TabSSH Web](https://github.com/tabssh/web) (self-hosted
browser client) are siblings that track this app's connection/backup/sync formats,
QR pairing payload, and built-in theme catalogue. Shared data works across clients
that implement the same format versions.

[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](https://developer.android.com)
[![License](https://img.shields.io/badge/License-MIT%20source%20%7C%20GPL--3.0%20app-blue.svg)](https://github.com/tabssh/android/blob/main/LICENSE.md)
[![Version](https://img.shields.io/github/v/release/tabssh/android?label=Version)](https://github.com/tabssh/android/releases/latest)
[![Min SDK](https://img.shields.io/badge/Min%20SDK-24-brightgreen.svg)](https://developer.android.com/tools/releases/platforms)
[![Build Status](https://github.com/tabssh/android/actions/workflows/ci.yml/badge.svg)](https://github.com/tabssh/android/actions/workflows/ci.yml)
[![Downloads](https://img.shields.io/github/downloads/tabssh/android/total?label=Downloads)](https://github.com/tabssh/android/releases)

---

## 📸 Screenshots

| Connections | Terminal | Host Key (TOFU) | Navigation |
|:---:|:---:|:---:|:---:|
| ![Connections grouped by environment](metadata/en-US/images/phoneScreenshots/1-connections.png) | ![Live SSH terminal with the key bar](metadata/en-US/images/phoneScreenshots/2-terminal.png) | ![First-connect host key verification](metadata/en-US/images/phoneScreenshots/3-host-key-tofu.png) | ![Navigation drawer](metadata/en-US/images/phoneScreenshots/4-navigation.png) |

| Settings | Cluster Commands | Snippets | Connection Editor |
|:---:|:---:|:---:|:---:|
| ![Settings](metadata/en-US/images/phoneScreenshots/5-settings.png) | ![One command run across selected hosts](metadata/en-US/images/phoneScreenshots/6-cluster-commands.png) | ![Snippet library](metadata/en-US/images/phoneScreenshots/7-snippets.png) | ![Editing a connection](metadata/en-US/images/phoneScreenshots/8-connection-editor.png) |

---

## ✨ Features

### Core SSH

- 📑 **Browser-Style Tabs** — Multiple concurrent SSH sessions; each tab gets its own `ChannelShell` on a shared JSch session
- 🔐 **Auth Methods** — Password, public key (RSA/ECDSA/Ed25519/DSA), keyboard-interactive
- 🔑 **Universal Key Support** — OpenSSH, PEM, PKCS#8, PuTTY; import or generate in-app
- 🖥️ **Full Terminal Emulation** — Termux TerminalEmulator (VT100/ANSI, 256 colors, vim/htop/tmux fully functional)
- 📁 **Integrated SFTP** — File manager with upload/download progress, remote editor, chmod
- 🧭 **Routing & Forwarding** — Reusable proxy / jump-host routes picked per-connection or set as a global default, plus local/remote/dynamic (SOCKS5) port forwards, all in one section
- 🧅 **Tor** — On builds that bundle `tor`, route SSH through its loopback SOCKS proxy; it is a fixed built-in entry (no setup, no route to create), starts on demand, stays up five minutes after the last connection so short sessions reuse it, and goes dormant when idle with reduced padding to save battery. Builds without the binary hide it. External SOCKS5 routes such as Orbot remain available.
- 🖼️ **X11 Forwarding** — Run graphical apps remotely via Termux:X11 or XServer XSDL
- 🌐 **SSH Config Import** — `~/.ssh/config` with RemoteCommand, SendEnv, RequestTTY, ProxyJump
- ⚙️ **Live connection defaults** — saved connections inherit global username, port, timeout, compression, theme, X11, and agent-forwarding settings until you customize a field; changing a global default updates every connection still inheriting it. Settings show Default or Custom for each registered setting and let you reset individual settings or a whole section.
- ❤️ **Always-on Keepalive** — 60s serverAliveInterval; idle sessions survive carrier NAT and Wi-Fi sleep
- 🚀 **Tmux/Screen auto-launch** — Per-profile auto-attach/create for tmux/screen/zellij + postConnectScript
- ⌨️ **Per-host PRE-key bindings** — Override the tmux/screen/zellij PRE prefix independently per host; blank falls back to the global default
- 🌐 **IPv4 / IPv6 selection** — Per-host auto/ipv4/ipv6 with fallback toast
- 🔗 **ProxyJump** — Multi-hop connections through bastion hosts
- ⏺️ **Session Recording** — Capture and replay raw terminal sessions (transcript)
- 🎥 **Session Video Recorder** — Record any tab (SSH, VNC, Panes) to mp4 via screen capture; SSH tabs can also record an asciinema `.cast`; videos save to `Movies/TabSSH`, casts to `Documents/TabSSH` on Android 10+ (both use `Movies/TabSSH` on older Android), and recordings can be shared after stopping
- 📟 **Telnet Hosts** — Plain-text legacy Telnet hosts kept in their own list, separate from SSH profiles; tap to connect in a terminal tab, long-press to edit or delete
- 🗃️ **Workspaces** — Save the currently open tabs as a named workspace and reopen them all later (or delete saved ones) from the terminal menu
- 🪟 **Panes** — Up to 6 SSH/Telnet/Mosh sessions tiled in a resizable grid inside one terminal tab; tap a pane to focus it, close individually or as a group (Disconnect All / Keep Running in Background); the tab closes when its last pane is closed or every pane session ends; auto-stacks to a single column on narrow screens
- ↕️ **Quick Horizontal Split** — Open a second SSH/Telnet/Mosh session below the active terminal; focus either terminal to route keyboard input there, and close the split from its visible header.

### Security

- 🔒 **Hardware-Backed Encryption** — Android Keystore integration (hardware security module when available)
- 👆 **Biometric Authentication** — Fingerprint and face unlock
- 🔐 **No Plaintext Storage** — All credentials encrypted with AES-256-GCM
- 🛡️ **Host Key Verification** — TOFU with SHA256 fingerprints and MITM detection
- 🚫 **Screenshot Protection** — Three levels: Disabled (nothing can be captured), Limited (secret-bearing screens and dialogs are blocked, the default) and Allow; the PIN screen and App Security are always blocked
- 📜 **Known Hosts** — View every trusted SSH host key, inspect its fingerprint, and delete individual hosts or clear all (Settings → App Security)
- 🔐 **Auto-Lock** — Configurable timeout; session-only credentials zeroed on background
- 📋 **Clipboard Auto-Clear** — Configurable TTL for pasted passwords

### UI/UX

- 🎨 **Material Design 3** — Google's latest design system throughout
- 🌈 **23 Built-in Themes** — Dracula, Solarized (Light/Dark), Nord, Monokai, One Dark, Tokyo Night, Gruvbox (Light/Dark), and 14 more
- 🎨 **Custom Theme Editor** — Full GUI in Settings → Terminal → Appearance; import/export JSON with WCAG 2.1 contrast validation
- ⌨️ **Custom SSH Keyboard** — 1–5 row on-screen bar optimized for vim/tmux/coding; drag-to-reorder keys within rows
- ⌨️ **Hardware Keyboard** — AltGr distinct from Alt; xterm modifier-encoded arrows (Ctrl-Right = `ESC[1;5C`), HOME/END/PG family
- 🗂️ **Tabs at Top** — TabBar flush at top; no toolbar chrome; navigation drawer from the menu button (edge swipes switch tabs on terminal screens)
- 👆 **Edge-Swipe Tabs** — Single-finger fling within 24dp of left/right edge switches tabs
- 🖱️ **Touchpad-Style Terminal Surface** — right-edge desktop scrollbar (xfce4/konsole-style drag-to-scrub), left-edge mouse-wheel zone (flick = one notch, drag = repeated notches, configurable lines per notch), everywhere else scrolls 1:1 like a trackpad
- 🗂️ **Hosts Sub-Tabs** — The Hosts tab splits into SSH, VNC, and Telnet lists, plus an Active list of open sessions shown only while a tab is open, with one search across all of them
- 🧭 **Command Palette** — Ctrl+Shift+K on a hardware keyboard opens a filterable list of destinations and terminal actions (settings, snippets, port forwarding, font size, send to all tabs); Ctrl+Shift+J opens a quick switcher for open tabs and frequent connections
- 🔁 **Active Sessions Strip** — Running tabs with live OSC 0/2 terminal title and connection-state dot
- 📋 **Copyable Error Dialogs** — Every error dialog has a Copy button for clean bug reports
- 🔍 **Find in Scrollback** — Floating search bar with prev/next, match counter, amber highlights, Ctrl+Shift+F shortcut

### Accessibility

- ♿ **TalkBack** — Full screen reader support
- 🔆 **High Contrast** — Enhanced visibility for low vision users
- 📏 **Adjustable Fonts** — 8–32pt, system monospace plus 9 bundled Nerd Font families (Cascadia Code, Fira Code, JetBrains Mono, and more)
- ⌨️ **Keyboard Navigation** — Fully keyboard-accessible
- 🌐 **Translations** — English, Spanish, French, German

### Advanced

- 📡 **Background Monitoring** — Periodic TCP reachability probes; down/recovery notifications; CPU/memory/disk threshold alerts via SSH; configurable cooldown (15 min–12 h)
- 📱 **Mosh Protocol** — Mobile shell for unstable connections with roaming support
- 💾 **Backup & Restore** — Export/import everything as a ZIP, encrypted when you set a password
- ☁️ **Cloud Sync** — Storage Access Framework (Google Drive, Dropbox, OneDrive, Nextcloud, local — no Google services dependency); AES-256-GCM + Argon2id + 3-way merge with explicit choices for conflicts and no timestamp-based silent winner; manual, periodic, and debounced sync-on-change modes
- 🔗 **Cross-Platform Compatible** — current sync and backup versions are shared with [TabSSH Desktop](https://github.com/tabssh/desktop) and [TabSSH Web](https://github.com/tabssh/web); each client must implement the matching format version
- 🏠 **Home Screen Widgets** — Quick-connect from launcher
- 📂 **Connection Groups** — Create groups from the host editor, choose emoji or named icons, expand/collapse folders, drag groups into custom order, and see group badges in search
- 🔍 **Search & Sort** — Real-time search, 8 sort options
- 📊 **Connection Statistics** — Visible "Connected N times • 2h ago" subtitle with relative last-connected time; connection counts are local-only per-device stats and never overwritten by sync; the Frequent list ranks hosts by a hybrid of usage count and recency decay; VNC hosts, Cloud Account instances, Hypervisor VMs, and Container hosts all track connection count and last-connected too, not just SSH/Telnet/Mosh hosts
- 🕘 **Connection History** — Saved connections you have opened (up to the 500 most recent), newest first, with target, last-connected time, and connection count; tap a row to reconnect (drawer → Connection History)
- 🛰️ **Cluster Commands** — Run one command (typed or picked from a snippet) over SSH on many selected saved connections in parallel (up to 10 at a time), with live per-host output, per-host success/failure, timing, cancel, and command history; a host is timed out only after it goes silent, never while it is still printing (drawer → Cluster Commands)
- 📝 **Snippets** — Quick command library with `{?name:default|hint}` variable placeholders; every snippet is pickable in the terminal, favorites first
- ⏺️ **Macros** — Capture and replay raw byte sequences (escape codes, modifier-composed Ctrl/Alt)
- 🎮 **Automation** — Tasker integration, intent-based actions, deep links
- ⬆️ **Update check** — About > Check for updates offers a newer build of your channel in the browser (F-Droid builds open F-Droid)
- 📊 **Multi-Host Dashboard** — Side-by-side CPU/memory/disk metrics across hosts; dashboard groups independent from connection groups, with a text action menu per group and edits that survive sync
- 📋 **Issue Reporting & My Pastes** — Upload diagnostics to Cairnbin (default cb.pste.us, with a changeable fallback server) and other paste services, keep a list of your pastes, and delete them on the server where the service supports it
- 🗓️ **Domain & VPS Renewal Tracking** — Track domain/VPS renewal dates with CSV/Markdown import-export and reminder notifications as expiry approaches; card rows with labeled details and a renewal-urgency color stripe, a summary of overdue and expiring entries, long-press multi-select to renew, cancel or delete several at once (past-due or canceled entries can be marked renewed from the renewal pill), plus per-tracker sort (name, renewal date, price) and filter (all, overdue, expiring soon, canceled) that persist across restarts

### Hypervisor Management

Manage virtual machines directly from TabSSH — no separate app required.

- **Proxmox VE** — Password login supports TOTP and recovery-code challenges; login tickets renew silently before they expire; API-token login is also available (tokens open SPICE and VNC consoles but not serial ones; a passkey-only account is not supported, add a TOTP factor or use a token); list/start/stop/shutdown/reboot/reset VMs and LXC containers; serial console (termproxy) with automatic VNC fallback; `last_connected` tracking
- **XCP-ng / Xen Orchestra** — XML-RPC direct host or Xen Orchestra REST + WebSocket; real-time VM state; snapshot/backup operations; pool/host info; auto-detects XO vs. direct; use Xen Orchestra with an API token for accounts protected by MFA
- **VMware vSphere / ESXi** — REST API; auto-detects ESXi vs. vCenter; password login or vCenter OIDC sign-in with PKCE and identity-provider MFA (OAuth supports REST operations; SOAP-based console, snapshot, and guest operations require password login)
- **QEMU/libvirt (KVM)** — SSH tunnel to host with password, key, or keyboard-interactive MFA; `virsh list` domain enumeration; start/shutdown/reboot/hard-reset; VNC console tunnelled over SSH (no VNC port exposure required); SSH fallback via ProxyJump when VNC not configured

> **OCI Compute** has moved to **Cloud Accounts** (see below) for a unified multi-cloud experience.

### Cloud Provider Management ☁️

Manage instances across 11 cloud providers from a single Cloud Accounts screen.

- **DigitalOcean** · **Hetzner** · **Linode** · **Vultr** · **AWS EC2** · **Google Cloud Compute** · **Azure VMs** · **Oracle Cloud (OCI)** · **Scaleway** · **UpCloud** · **Hostinger**
- Live instance state (running / stopped / transitioning) with color-coded status dots
- **Start / Stop** power toggle per instance
- **Restart** (graceful) and **Force Restart** (hard power-cycle) for running instances
- **Connect** shortcut — launches SSH session to running instances with a public IP
- Accounts editable after creation; OCI credentials importable from `~/.oci/config` via file picker

### Container Management 🐳

Portainer-class container management over the SSH connections you already have — no agent, no exposed API port. **Docker, Incus, Podman, and LXC/LXD** are supported at full parity.

- **Containers** section in the Infra tab — add any saved SSH connection as a container host, or give the host its own custom SSH endpoint (address, port, username, password/key/identity — password Keystore-only) kept separate from your connection list; pick the **Engine** (Docker, Incus, Podman, LXC/LXD) the same way you pick a hypervisor type
- **Per-host dashboard** — opens on a Dashboard summarising the host, then Containers, Stacks, Images, Volumes, Networks (Incus/LXC also get Snapshots, Profiles, Projects, since Docker/Podman have no equivalent)
- **Containers** — start/stop/restart/pause/kill/rename/remove, live-follow logs, live stats, inspect
- **Enter Terminal** — one tap opens an exec shell into a container as a normal swipeable terminal tab (shell auto-detected)
- **Images / Volumes / Networks** — list, inspect, create, remove, prune; image pull with per-layer progress
- **Compose stacks, paste-first** — paste a complete `compose.yaml` and it's saved to a configurable remote directory (default `/srv/$USER/compose/{name}`, created automatically) with up/down/pull/restart (through `composemgr` when the host has it) and per-service status; action output shows the exact command selected, and stacks that are down stay listed so you can edit and restart them
- **Single-container run configs** — form-based `run.yml` editor mirroring `docker run` flags, with a raw-YAML advanced toggle
- **Watchtower-style updates** — a background worker checks registry digests and flags stale containers (notification + badge); stacks are listed and updated under their name, with Update all per host or for everything; Check all now drops updates whose container or compose directory is gone, or that cannot be confirmed because the host is unreachable or a check errors (and says so), and the update dialog streams live output. Settings resolve in three tiers, most specific winning: global (Settings > Monitoring), per host, and per image or compose stack, each able to inherit; a per-host **Updates** tab shows available updates and edits every level, and a **Container Updates** page (drawer, Insights) lists pending updates across all hosts with a count badge, plus Check all now and Update all. One notification covers every pending update and opens that page. Opt-in auto-apply updates unattended: standalone containers are recreated with automatic rollback, compose containers are updated through compose as a whole project (`composemgr --dir {dir} down; pull; up` when installed, otherwise `docker compose` / `docker-compose`) and never with `docker run`
- **Registry support** — Docker Hub (anonymous token flow) and private registries (Basic/Bearer); credentials stored in the Android Keystore only
- **Hybrid transport** — engine API over an SSH unix-socket forward when sshd allows it (`AllowTcpForwarding` + `AllowStreamLocalForwarding`), automatic fallback to the CLI over SSH exec with actionable hints — works either way
- **Socket auto-discovery** — leave the socket field blank to probe the engine's standard locations and remember what's found, or pin an exact path / `tcp://host:port` / `ssh://user@host` for unusual setups

### VNC Console *(alpha)* 🖥️

Pixel-perfect graphical console access to VMs — no separate VNC viewer required.

- RFB protocol client with Tight, ZRLE, Zlib, CopyRect, Hextile, CoRRE, RRE encoding support
- ServerFence / ClientFence handshake (required for Proxmox vncproxy)
- ExtendedDesktopSize (SetDesktopSize) resize negotiation
- VNC password authentication with correct DES challenge-response (RFC 6143 §7.2.2)
- Proxmox WebSocket VNC via `vncproxy` API (`websocket=1`) — binary WebSocket frames, no separate port mapping required
- X11 keysym translation from Android `KeyEvent` — all modifier keys (Ctrl, Alt, Shift, Super), F1–F12, arrow cluster, Home/End/PgUp/PgDn
- Custom SSH keyboard bar and system keyboard both work inside VNC sessions
- Tunnelled over SSH for QEMU/libvirt — no VNC port needs to be exposed to the network

### SPICE Console 🖥️

- Native SPICE client for VM consoles that opens as a swipeable tab, used when the APK ships the native SPICE library
- Opens virt-viewer `.vv` console files, including Proxmox downloads that require an HTTP CONNECT proxy
- **Proxmox VE** — QEMU VMs try `spiceproxy` first, through the HTTP proxy it returns, then VNC, then the serial console
- **QEMU/libvirt** — detects a SPICE display via `virsh domdisplay` and tunnels it over SSH
- Falls back to VNC automatically when SPICE is unavailable

---

## 📦 Installation

### GitHub Releases

Download from [Releases](https://github.com/tabssh/android/releases):

| APK | Use case |
|---|---|
| `tabssh-android-universal.apk` | **Recommended** — all devices |
| `tabssh-android-arm64.apk` | Modern 64-bit ARM |
| `tabssh-android-arm.apk` | Older 32-bit ARM |
| `tabssh-android-amd64.apk` | x86_64 (Chromebooks / emulators) |
| `tabssh-android-x86.apk` | x86 32-bit |

1. Download `tabssh-android-universal.apk`
2. Enable **Install from Unknown Sources** in Android Settings → Security
3. Open the APK and tap **Install**
4. Launch TabSSH. Grant file access only when using a feature that requests it; enable notifications in Settings → General when you want alerts.
5. Add a connection and connect

### F-Droid

Submission metadata lives in `metadata/`; run `./scripts/prepare-fdroid-submission.sh` to bundle it for upload. Listing pending review.

### Requirements

- **Minimum:** Android 7.0 (API 24)
- **Recommended:** Android 8.0+ (API 26) for best performance
- **Storage:** 50 MB free
- **RAM:** 512 MB minimum

---

## 🚀 Quick Start

```
Add connection → Tap "+" → enter host/port/username → save
Connect        → Tap profile → accept host key → connected
New tab        → Tap "+" in TabBar, or Ctrl+Shift+T
SFTP           → Tap the folder icon in an active session
VNC console    → Infra → Hypervisors → tap VM → tap VNC/Console
Cloud          → Infra → Cloud → tap account → view live instances
```

---

## ⚠️ Known Limitations

- **`lastlog`/`lastb` under Mosh** — Mosh sessions won't show the usual "last login" banner. That's upstream `mosh-server` behavior (it starts a fresh PTY session detached from the bootstrapping SSH login), not a TabSSH bug.
- **Swipe (glide) typing is not supported in terminal sessions** — a terminal must receive raw key events (Ctrl, Esc, arrows), so TabSSH asks the keyboard for a raw input field, and keyboards such as Gboard turn swipe typing off for those. Tap-type, or use another input method such as the on-screen keyboard row. This is a deliberate choice, not a bug.
- **X11 forwarding on Mosh tabs rides the SSH session, not Mosh's UDP transport** — Mosh only ever carries terminal I/O over UDP; it has no channel of its own for X11. When a Mosh profile has X11 forwarding enabled, TabSSH keeps the bootstrap SSH session open for the life of the tab specifically to carry the `x11-req`/X11 channel, alongside the independent Mosh UDP connection for the terminal itself.

---

## 🔐 Security

**Report vulnerabilities privately via [GitHub Security Advisories](https://github.com/tabssh/android/security/advisories/new)** — reports are encrypted and not visible publicly until a fix is released. See [SECURITY.md](.github/SECURITY.md) for full scope, SLA, and attribution policy.

- AES-256-GCM for all stored credentials
- Android Keystore (hardware-backed when available)
- Host key TOFU with SHA256 fingerprints
- Zero telemetry, zero analytics, zero external network requests except SSH/cloud connections
- Session-only credentials zeroed from memory when the app backgrounds
- OWASP Dependency-Check on every release build

---

## 🎨 Themes

23 built-in themes: **Dracula**, **Solarized Light/Dark**, **Nord**, **Monokai**, **One Dark**, **Tokyo Night**, **Gruvbox Light/Dark**, **Tomorrow Night**, **Catppuccin Mocha**, and 12 more.

**Custom themes:** Settings → Terminal → Appearance → Theme Editor. Import/export JSON:

```json
{
  "name": "My Theme",
  "colors": {
    "background": "#1e1e1e",
    "foreground": "#d4d4d4",
    "cursor": "#00ff00"
  }
}
```

---

## 📊 Stats

| Metric | Value |
|---|---|
| Kotlin files | 446 |
| Lines of code | ~147,900 |
| Activities | 51 |
| Fragments | 30 |
| Services | 3 (`SSHConnectionService`, `VncKeepAliveService`, `SessionRecordingService`) |
| Built-in themes | 23 |
| Translations | 4 (EN/ES/FR/DE) |
| APK variants | 5 (universal + 4 arch-specific) |
| Hypervisor backends | 4 (Proxmox, XCP-ng, VMware, QEMU/libvirt) |
| Container engines | 4 (Docker, Incus, Podman, LXC/LXD) |
| Cloud providers | 11 (DO, Hetzner, Linode, Vultr, AWS, GCP, Azure, OCI, Scaleway, UpCloud, Hostinger) |
| Room DB version | 1 (fresh baseline after the one-time reset) |
| Trackers | 2 (Domain Tracker, VPS Hosting Tracker) |

### One-time data reset

This release resets stale on-device TabSSH data once because settings, storage
and shared data formats are changing. The reset deletes profiles, identities,
keys, accounts, preferences, databases (including the audit log), Keystore
entries, scheduled work, app-private files, device-protected data and
app-specific external files. It preserves `ssl/`, `tor/` and `i2p/` directories.
Exports and files selected through SAF or shared storage are untouched. Users
must reconfigure the app and create new backups and sync packages; previous
data cannot be restored. Backup versions 3 and 4 and sync packages other than
`TABSSH_SYNC_V1` with payload `formatVersion` 1 are rejected. Room schema
changes do not use migrations until the user declares a migration era at a
named specification version.

---

## 🤝 Contributing

See [CONTRIBUTING.md](.github/CONTRIBUTING.md) for guidelines.

```bash
git checkout -b feature/my-feature
# make changes
make check          # Docker compile, ktlint/Android Lint, JVM and helper regression tests
# open pull request
```

---

## 🙏 Acknowledgments

- **[JSch (mwiede fork)](https://github.com/mwiede/jsch)** — modern SSH2 (chacha20-poly1305, aes256-gcm, curve25519, ed25519)
- **[Termux Terminal Emulator](https://github.com/termux/termux-app)** — VT100/ANSI terminal core
- **[Material Design Components](https://material.io/)** — UI framework
- **[BouncyCastle](https://www.bouncycastle.org/)** — cryptography
- The ConnectBot and JuiceSSH teams for pioneering Android SSH

---

## 💬 Support

- 🐛 **Bugs / Features:** [GitHub Issues](https://github.com/tabssh/android/issues)
- 💬 **Discussion:** [GitHub Discussions](https://github.com/tabssh/android/discussions)
- 📧 **Email:** git-admin+support@casjaysdev.pro

---

## 🛠️ Development

### Prerequisites

**Build and test**
- Docker 20.10+ and Docker Compose 2.0+
- The Android SDK, JDK, Gradle, and ADB client run in the project toolchain container; none need to be installed on the host.
- Device tests, install, and logs use the host ADB server at `127.0.0.1:5037`. Set `ADB_SERVER_SOCKET` to use another endpoint.

### Build Commands

```bash
make build      # Debug APKs → $PROJECT_TMP_DIR/android/build/   (~5 min, Docker-cached)
make check      # Docker: compile, ktlint/Android Lint, JVM, temp, release-note and workflow-policy checks
make install    # Install to a connected device through the toolchain container
make logs       # Tail logcat through the toolchain container
make test       # check + instrumented/UI tests when a device is reachable
make clean      # Remove build artifacts
```

### Build Environment

`make` sets `PROJECT_TMP_DIR` to `${TMPDIR:-$HOME/.local/tmp}/tabssh/tabssh`, matching `project_org` and `internal_name` in `IDEA.md`; Gradle requires this path for build outputs and caches. Override it when you need a different project-scoped temp location. UI test screenshots, test-SSH server credentials/state, and emulator logs use unique run directories under `$PROJECT_TMP_DIR/runs/`. Test-SSH artifacts are owner-only and are removed with their server by `scripts/start-test-sshd.sh stop`. AVD data is cached under `$PROJECT_TMP_DIR/android/avd/`. `VERSION` defaults to the non-empty `release.txt` value, then the short Git commit id, then `devel`. `BUILD_EPOCH` is captured once by `make` and drives the version code; direct Gradle builds use the current time, except reproducible F-Droid builds, which require it explicitly.

Signed builds read `KEYSTORE_PATH` (optional; defaults to the project-root `keystore.jks`), `KEYSTORE_PASSWORD` (required), `KEYSTORE_ALIAS` (defaults to `tabssh`), and `KEY_PASSWORD` (optional; falls back to `KEYSTORE_PASSWORD`). `make` supplies the documented local-only defaults for its ignored development keystore; CI release workflows receive signing values from protected provider secrets. Do not put production signing secrets in project files.

`NVD_API_KEY` is optional and enables the OWASP Dependency-Check feed in local or CI scans. Without it, that scan is skipped. Device commands use `ADB_SERVER_SOCKET` when set; otherwise they connect through the host ADB server at `127.0.0.1:5037`.

Production releases are built by the `release.yml` workflow when a stable tag is pushed (`MAJOR.MINOR.PATCH` with an optional leading `v` or `V`). Beta releases are built by `beta.yml` when a `-beta` tag is pushed (`YYYYMMDDHHMMSS-beta` or `MAJOR.MINOR.PATCH-beta`); there is no beta branch.

### Project Structure

```
android/
├── app/src/main/java/io/github/tabssh/
│   ├── cloud/          # Cloud provider clients + CloudInstanceState
│   ├── crypto/         # AES-GCM, Keystore wrappers, key storage
│   ├── hypervisor/     # Proxmox, XCP-ng, VMware, libvirt, OCI API clients,
│                       #   VNC RFB and SPICE console clients
│   ├── ssh/            # SSHConnection, SSHSessionManager, port forwarding, X11
│   ├── sftp/           # SFTP browser and file transfer
│   ├── terminal/       # TermuxBridge, TerminalView
│   ├── storage/        # Room DB (v1), DAOs, entities
│   ├── sync/           # SAF-based 3-way merge sync (TABSSH_SYNC_V1, shared
│                       #   with the Desktop and Web sibling apps)
│   ├── backup/         # ZIP backup/restore (encrypted when a password is set)
│   └── ui/             # Activities, Fragments, Adapters, ViewModels
├── app/src/main/res/   # Layouts, strings, themes, drawables
├── app/schemas/        # Current Room schema baseline
├── .github/workflows/  # CI/CD (ci, security, devel, beta, release,
│                       #        mosh-binaries, spice-libs, tor-binaries)
├── docker/             # docker-compose.yml (build/test services)
├── scripts/            # Build and automation scripts
├── metadata/           # F-Droid metadata
├── Makefile
└── release.txt         # Optional local-build version (empty = devel rule)
```

### 🐳 Docker Build

Build and test toolchains run inside Docker — no host Android SDK, JDK, Gradle,
or ADB client is required. A connected device or emulator is accessed through
the host ADB server.

```bash
# Build debug APKs
docker compose -f docker/docker-compose.yml run --rm tabssh-build

# Or via make (recommended)
make build
```

The `casjaysdev/android:latest` toolchain image contains the Android SDK, JDK 17, and Gradle. It is maintained externally — this repo builds no toolchain image of its own.

---

## 🌐 Sibling Apps

TabSSH is a three-platform ecosystem; Android is the reference implementation.
Shared sync and backup data is byte-compatible among clients implementing the
current versions. The one-time reset intentionally rejects older sync and
backup formats:

- [**TabSSH Desktop**](https://github.com/tabssh/desktop) — a single static Rust
  binary for Windows, macOS, Linux, and BSD, with system tray, direct `~/.ssh/`
  access, and CLI invocation
- [**TabSSH Web**](https://github.com/tabssh/web) — a self-hosted web client
  (a self-hosted Termius/Termix alternative) for browser access with no install,
  plus server-blind end-to-end encrypted sync and device pairing for the native apps

Changes to shared formats and the theme catalogue are specified in IDEA.md's
"Must be compatible with" section. A breaking format change requires updating
all clients that exchange that data.

---

## 📄 License

The source code is MIT. Every built APK and AAB is GPL-3.0-or-later. Both, with the third-party attributions, are in [LICENSE.md](LICENSE.md); the app shows the same file under About > License.

```
Copyright (c) 2024 TabSSH Contributors
```
