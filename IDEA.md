## Project description

TabSSH is an Android SSH client that brings browser-style tabbed sessions to the terminal. Users manage multiple concurrent SSH connections as swipe-able tabs, browse remote filesystems over SFTP, manage SSH keys and reusable credential identities, and optionally control Proxmox, XCP-ng, VMware, QEMU/libvirt, and OCI hypervisors, cloud instances, and container hosts (Docker, Incus, Podman, LXC/LXD) — all from a single app. Sync across devices uses Android's Storage Access Framework so users supply their own cloud storage (Drive, Dropbox, Nextcloud, local, etc.) with no cloud accounts required by the app itself.

Android is the reference implementation of the TabSSH ecosystem. TabSSH Desktop
(`../desktop`, Windows/macOS/Linux/BSD) and TabSSH Web (`../web`, self-hosted
browser client) are siblings that must interoperate with this app, not just
resemble it: the same encrypted sync blob, backup archive, QR pairing payload,
and theme file must work unmodified across all three. Any change here to a
shared format is a breaking change for both siblings until they catch up — see
"Must be compatible with" below.

## Project variables

project_name: tabssh
project_org: tabssh
# STABLE — set at first-time setup; change only on an explicit rename or fork reset
internal_name: tabssh
# STABLE — set at first-time setup; change only on an explicit rename or fork reset
internal_org: tabssh
# FROZEN across renames — shipped applicationId; reset on a fork
app_id: io.github.tabssh
min_sdk: 24
license: MIT
binary_license: GPL-3.0-or-later
# views — existing app with XML layouts
ui_toolkit: views
di: manual
store_targets: fdroid, provider-releases
form_factors: phone, widget
repository: https://github.com/tabssh/android
desktop_sibling: ../desktop
web_sibling: ../web

### Applicability

database: yes
network: yes
notifications: yes
background_work: yes
backup_sync: yes
media: no
dynamic_color: no

### Toolchain

# The maintained toolchain image (AI.md PART 4), shared by the GitHub
# workflows and local Docker builds for reproducibility
build_image: casjaysdev/android:latest
kotlin: 2.5.0
agp: 9.5.3
gradle: 9.9.4
compile_sdk: 37
compile_sdk_minor: 2
target_sdk: 37
# Sole HTTP client app-wide (PART 9), never mixed with Retrofit or Ktor
http_client: OkHttp

## Business logic

### Bundled assets

Terminal fonts: Nerd Fonts v3.5.1 (https://github.com/ryanoasis/nerd-fonts), licenses checked 2026-12-24, fetched at build time by `scripts/fetch-fonts.sh`. Each is the Regular weight, unmodified apart from its file name. The notices are in `LICENSE.md`, section 3.

- JetBrains Mono: OFL-1.1
- Fira Code: OFL-1.1
- Hack: MIT and Bitstream Vera
- Cascadia Code: OFL-1.1
- Source Code Pro: OFL-1.1
- Meslo LG: Apache-2.0
- Roboto Mono: Apache-2.0
- Ubuntu Mono: Ubuntu Font Licence 1.0
- DejaVu Sans Mono: Bitstream Vera; DejaVu changes public domain

Terminal color themes: the built-in palettes follow published themes, checked against their sources on 2026-12-24. Each one's source, copyright and license (MIT or Apache-2.0) is in `LICENSE.md`, section 3, "Terminal color themes"; only colors are used, converted to the app's theme format.

Host key emoji table: the Matrix specification's SAS verification emoji (Apache-2.0), attributed in `LICENSE.md`, section 3.

### Core SSH features the app must have
- Multi-tab SSH sessions modeled on browser tabs — swipe and keyboard navigation between live sessions
- Panes — tile up to 6 SSH/Telnet/Mosh sessions inside one terminal tab, arranged as an automatic grid, side by side, stacked, one large pane on the left, or one large pane on top (chosen when editing the group or from the terminal menu while it is open, and saved on the group); the panes always fill the space, so closing one makes the rest grow; tap a pane to focus it; Sync Input mirrors typing from the focused pane to every other pane and highlights all pane tiles while on; close individually or as a group (Disconnect All / Keep Running in Background); the tab closes when its last pane is closed or every pane session ends; the automatic grid stacks to a single scrolling column on narrow screens (a layout picked on purpose applies as chosen)
- Quick horizontal split — open a second SSH/Telnet/Mosh host below the active terminal; terminal touches and the focus control select the input target for IME, hardware, and custom-keyboard input; keep a visible close control while the split is open; close the split after a clean shell exit and keep unexpected disconnects visible for inspection or manual close.
- Full VT100/ANSI/xterm-256color terminal emulation
- Touch text selection (double-tap or long-press a word, drag the handles) with Copy, Select All, Paste and a Block button on the selection bar. A selection is confined to the border-to-border pane it starts in (a column holding a vertical-line glyph on an unbroken run of at least a sixth of the screen rows is a border, and only in a full-screen program on the alternate screen), so selecting in vim, neovim, tmux or herdr never takes in the pane beside it; with no borders on screen it is ordinary running text, Select All takes the whole screen, and Block selects a plain rectangle
- Pasted text arrives as it was copied, and a paste never runs a command the user did not choose to run. When the program has turned on bracketed paste the text goes in as one block with its line breaks intact, to be run by pressing Enter; a single line never presses Enter. A multiline terminal paste without bracketed paste is shown in an editable preview: Send (or Ctrl+Enter) sends it as shown, Join into one line replaces the breaks with spaces, Cancel sends nothing. VNC and SPICE multiline pastes also show the preview, then Send transfers the whole block through the guest clipboard and one paste shortcut so line breaks are not sent as Enter keys; VNC clipboard text must fit ISO-8859-1 and SPICE requires a connected guest agent. Under Sync Input the preview appears if any pane would run lines, and each pane gets the paste in its own mode. This holds for every way of pasting, including keyboard clipboard suggestions, and a pasted end-of-paste marker is dropped
- Editable form fields show a trailing clear action when they contain text. The clear icon has its own Material end-icon area, so it does not cover text, selection handles, or copy gestures; password visibility, dropdown, and other specialized end actions keep their existing controls
- Copying keeps real line breaks and joins rows the terminal wrapped; a long link, path or hash that a full-screen program cut at the screen edge is rejoined
- Host pickers list one machine once: a container host linked to a saved connection or cloud instance, and a cloud instance whose address or name is a saved connection's host, are left out in favour of the saved connection, which then carries the Cloud badge (a saved selection is never dropped)
- Link detection reads each pane on its own in a full-screen program: a link the program wraps at its pane edge (the row reaches the pane's right edge and the next row resumes at its left edge) is one link, underlined on every row and tappable from any, and a pane border beside it is never part of it
- SSH authentication: password, SSH key (RSA, ECDSA, Ed25519, legacy DSA; OpenSSH, PEM, and PuTTY .ppk formats), keyboard-interactive
- SSH key management: import (file / paste), generate (RSA, ECDSA, Ed25519), fingerprint display, passphrase protection, OpenSSH certificate attachment
- Reusable credential identities (username + auth method) that can be attached to multiple connections; passwords live only in the Android Keystore under the identity alias and are never part of the Room entity. When a connection links an identity, the identity's username is the one the server logs in as and the connection's own User field is not used, which that field says whenever the two differ
- Setting precedence is app/model default, then the current global setting, then an explicit saved-connection override. Saved connections inherit global username, port, connection timeout, compression, theme, X11 forwarding, and agent forwarding until that field is explicitly customized; existing nullable route, server-alive interval, font size, port-knocking, and multiplexer values keep their current inherit behavior. An inherited value follows each later global change. A custom value stays fixed until reset to the global default. Settings show Default or Custom and provide a reset action without an inherit checkbox for each setting.
- Jump host (ProxyJump) support
- Port forwarding: local, remote, dynamic (SOCKS5)
- Port knocking before connect
- Agent forwarding
- SFTP file browser with upload, download, rename, chmod, delete; remote file editor; SCP upload fallback
- Session recording and replay (transcript) — transcripts stay on-device and must be readable by the user outside the app
- Session video recorder — screen capture to mp4 for any visible tab (SSH, VNC, Panes); SSH tabs choose between Terminal Cast only (the default — an asciinema v2 `.cast` with no screen capture and no capture consent prompt), Video only, or Video + Terminal Cast recording the `.cast` alongside the mp4, captured independently of the session transcript recorder so neither recorder can interfere with the other; on Android 10+ videos save to `Movies/TabSSH` and casts to `Documents/TabSSH` (legacy Android stores both in `Movies/TabSSH`); both offer a post-stop Share action; recording pauses (not stops) when the user swipes away from the recorded tab and auto-stops with a toast if that tab is closed
- Recordings browser — one list of everything the recorders produce (videos, terminal casts, session transcripts) from any tab type, filterable by kind, with per-item actions: play/share videos, upload/share casts, view transcripts, delete any; reachable from the terminal menu and from settings
- Dedicated Recording & Transcripts settings screen — recording and transcription options live in their own settings section (not under Terminal), so they apply to every tab type that can record and leave room for new recording features
- `~/.ssh/config` import
- Bulk import: CSV, JSON, PuTTY .reg, Terraform `.tf` config files — each format maps its fields onto connection profiles (host, port, user, auth, group)
- Connection groups can be created and assigned in the host editor, use named or custom emoji icons, and support drag ordering for the Custom group sort.
- Custom on-screen keyboard with configurable rows
- Find-in-scrollback
- Snippet library (every snippet is pickable from the terminal, favorites first, including ones never run) with `{var}` and `{?name:default|hint}` placeholder substitution — placeholders are filled through a prompt UI at run time
- Macro library — record raw byte sequences and replay them into any session
- Mosh support — sessions must survive IP changes and network roaming
- Telnet connections alongside SSH (plain-text legacy protocol, clearly separated from SSH profiles)
- X11 forwarding to a local Android X server (XServer-XSDL / Termux:X11)
- Terminal multiplexer integration (tmux / screen / zellij / Herdr) — auto-attach, create-new, and ask-on-connect modes, automatic detection of a running multiplexer, and a manual override picker
- Post-connect script execution
- Per-connection color tags, font size overrides, custom themes
- URL detection on long-press
- Performance dashboard with configurable monitor slots per host and metric graphs
- Multi-Host Dashboard — side-by-side CPU/memory/disk metric graphs across hosts, grouped independently from connection groups; on wide windows host cards sit in columns and group headers span the full width
- Domain & VPS Renewal Tracking — two trackers (Domain Tracker, VPS Hosting Tracker) for upcoming renewal dates, with CSV/Markdown import-export (re-importing updates tracked rows instead of duplicating: a domain is matched by its name, a VPS host by its IPv4 then IPv6 address, or by tenant and hostname when it has no address; reminder settings, notes and canceled state are kept, and a changed expiry or renewal date restarts the reminder), reminder notifications as expiry approaches (and once when past due), long-press multi-select to renew, cancel or delete, and a renewed-or-canceled prompt for past-due or canceled entries
- Tracker links: an SSH connection belongs to the tracked VPS host whose IPv4 or IPv6 address (or linked domain, or fully qualified hostname) it uses; the VPS entry's linked-domain field may list several domains separated by commas. A tracked domain points at saved SSH connections through its Linked host: null automatic (connections whose host is the domain or sits under it, longest tracked domain wins, plus connections to a VPS that lists the domain), empty none, otherwise a connection id, and many domains may name one connection. Links are computed each time and stored only as these optional overrides (`connections.vps_link`, `domains.linked_host`; added in schema 32). The connection screen shows the VPS match with its renewal date and offers the override; the Domain edit screen offers the Linked host; each tracker entry lists its connections with a tap-to-connect row; renewal reminders name them. Exports stay valid in their own format: the ssh_config holds only OpenSSH directives, the Domain CSV is the five-column file plus a Linked host column (host address, `none`, or blank) only when a link exists, and the VPS markdown keeps its bracketed linked domains
- Touchpad-emulating terminal surface with three distinct zones: a left-edge wheel zone (mouse-wheel-notch scrolling — a quick flick fires one notch, a sustained drag repeats one notch per line of travel; notch size is user-configurable, default 3 lines), a right-edge desktop-terminal scrollbar (konsole/xfce4-terminal style) — a persistent track and draggable thumb that scrolls the terminal's own scrollback, the thumb fills the track when there is nothing to scroll back through — and everywhere else acting as a 1:1 touchpad (proportional drag/swipe scrolling, no gearing); swipe left/right still changes tabs; none of the three zones may interfere with each other or with left/right tab-switch swipes
- Per-session status notifications — every open tab gets its own shade entry (even when tabs share one host), tapping jumps to that exact tab, a Disconnect action closes just that session, and entries clear as soon as their tab closes

### Security requirements
- All passwords and private key passphrases must never be stored in plaintext or in the database. Passwords and private key passphrases are stored in Android Keystore-backed storage.
- Credential storage with tiered access levels: never / session-only / encrypted / biometric — encrypted tiers are backed by hardware-backed device key storage
- Security Lock: after the app has been in the background longer than the chosen timeout, the device biometric or screen lock is required to continue (skipped when the device has neither); Biometric Authentication is off until the user turns it on, and then also offers fingerprint/face on the PIN screen; the PIN always remains available
- Biometric unlock for stored passwords — re-authentication gates every read; encrypted credentials persist until the user removes them, never expiring on a timer (no TTL)
- App-lock PIN with a failed-attempt lockout — the PIN must never be stored in plaintext or in any recoverable form
- Screenshot capture prevention at three levels in Settings > App Security: Disabled (every screen blocked), Limited (the default: screens and dialogs that show secrets such as container environment values and logs, the Compose and run-config editors and the registry and sync password dialogs are blocked), and Allow (everything may be captured). The PIN screen and Settings > App Security are blocked at every level. An older "prevent screenshots" setting becomes Disabled
- SSH host key verification on first connect (TOFU) with SHA-256 and emoji fingerprint display; Settings > App Security lists every trusted host key with its details and lets individual hosts be deleted, as well as cleared all at once
- Clipboard auto-clear after copying sensitive values (off by default; 30 s, 1 min, or 5 min) — never wipes clipboard content that another app put there
- Three logs with different jobs. The debug log defaults to on in debug and devel builds and off in production builds, and the user can turn it on or off at any time in any build (Settings > Logging); whenever it is on it records everything the app does (debug through error, including exceptions that code deliberately ignores) and is sanitized before it is written. The application log is always on in every build, sanitized, and records every warning and error without debug detail. The audit log is unsanitized because masking would defeat its purpose, and stays on the device
- Audit log of SSH commands and session events — stays on-device, with user-configurable size (MB) and age (days) retention caps and separate command/output capture toggles

### Sync and backup
- Cross-device sync via SAF — user supplies any DocumentsProvider (Google Drive, Dropbox, OneDrive, Nextcloud, local); app embeds no cloud SDKs
- Sync can run manually, periodically, or after database edits when sync-on-change is enabled; edit-triggered runs are debounced.
- Cross-device merge uses a base/local/remote three-way comparison. Every per-item conflict is shown for an explicit user choice (keep local / keep remote / keep both where supported); timestamps never choose a side silently. A background sync preserves both sides, stores each conflict, posts a notification, and offers it for resolution when the app opens, without requiring a visit to the Sync screen
- Saved connection values and their Default/Custom override metadata sync as one connection row, so conflict resolution never separates a value from its inheritance state.
- Every conflict and its resolution is recorded in a dedicated Sync Log, viewable in the app; conflicts never go to the application or debug log, which stay reserved for genuine app faults
- Reusable network routes (proxies and SSH jump hosts) sync device-to-device like port-forward rules — full row, with conflicts surfaced for explicit resolution and no secrets to keep Keystore-bound
- Bundled Tor is shown only on devices whose build includes its native binary, as a fixed, pinned "Tor (built-in)" entry in Routing & Forwarding with no toggle, edit or delete; it is not a route the user creates, and the Add route screen offers only custom SOCKS, HTTP and SSH jump routes. It stays pickable as a connection's route and as the default route. Tor starts when a connection uses it, stays up five minutes after the last one closes so short sessions reuse one process, goes dormant after ten idle minutes, and runs with reduced connection padding to save battery. A connection through Tor is given at least 60 seconds to connect, because building a circuit to the destination takes longer than the 15 second default, and Tor accepts a destination given as an IP address. Tapping the entry shows its status and a check that reports whether bootstrap and the SOCKS5 listener both work.
- Dashboard configuration (Multi-Host Dashboard groups and their hosts) carries an edit time, so a sync keeps the newer copy and a local edit starts a sync
- Remote commands run over SSH (cluster commands, compose actions, libvirt) and image pulls are limited by silence, not by total time: the limit counts from the last output, a command that keeps printing is never cut off, and only a stream that goes quiet for the whole limit ends. A hard ceiling stops a stream that never ends
- A connection's remote command runs in a terminal tab, so it gets a PTY unless `requestTTY` is `no` or the command is the SFTP subsystem (`sftp`, `internal-sftp`). composemgr actions also get a terminal, with color off
- Multi-host (cluster) commands get a terminal with color and pagers off. They cannot be typed into, so one that stops at a password prompt is ended with that explanation, and a non-zero exit status marks the host as failed
- Sync-on-change ignores writes that change nothing sync carries, such as a key's last use, a host key's last verification, a host's last-connected time and count (these travel with the periodic or manual sync) and the results of a container update or host availability check
- A sync run that would write the content the sync file already holds leaves the file untouched. The key derived from the sync password is kept while the app runs and the file's salt is reused, each write taking a new random IV; backups take a new salt every time
- A paste uploaded without a title is named `TabSSH {version} {date}`, and runs of empty lines in it are reduced to one
- Restoring a backup in merge mode keeps the passwords and key material already on the device; every secret that cannot be restored is reported
- Backup and restore intentionally leave out the paste records (see the matrix); everything else the app stores is covered
- Encrypted sync files and backups carry a version tag (`TABSSH_SYNC_V1` with payload `formatVersion` 1; backup archive version 5), a key-derivation tag (Argon2id) and a cipher tag (AES-256-GCM, 256-bit key, byte 24 of the header). Unsupported versions and algorithm tags are refused.
- End-to-end encrypted sync — a user passphrase is required, there are no server-side keys, and sync data is never readable by the storage provider
- Backup and restore as a portable archive covering everything the app stores — encrypted when the user sets a password, plaintext when they do not. Backup version 5 is the only accepted version; older archives are rejected.
- Stored secrets (SSH private keys and passphrases, connection, identity, hypervisor, VNC, telnet, container host and registry credentials, cloud API tokens, OCI private keys) are exported only in a password-encrypted backup, as a separate encrypted section; a backup made without a password contains no credentials at all, and choosing one shows a warning naming what is left out

#### Sync coverage matrix

Every user-authored entity syncs behind a toggle in Sync Settings — one
toggle per entity, except that the five container entities share a single
Containers toggle. All default on except dashboard config, which stays
per-device until the user opts in. What deliberately does not sync:

| Entity | Syncs | Backed up | Why |
|---|---|---|---|
| Connections, keys, identities, groups, workspaces, themes, snippets, macros | yes | yes | user-authored |
| Host keys, trusted certificates | yes | yes | trust state is per-user, not per-device |
| Hypervisors, hypervisor accounts, cloud accounts, container hosts, registry credentials, compose stacks, single-container configs, auto-update policies | yes (settings only) | yes | user-authored |
| What a device observed: pending container updates, last update check and last digest, monitor up/down state and last seen up, container host check time | no | no | per device; syncing it let a stale copy overwrite fresh results |
| Cloud and hypervisor live inventory and observed state (displayed names, addresses, status, resource details, provider metadata) | no | no | per-device Room cache owned by the saved cloud account or hypervisor profile; refresh from the provider so stale state never syncs or enters a backup |
| VNC hosts/identities, telnet hosts, port forwards, network routes (the built-in Tor entry is created on each device), pane groups, monitor slots, dashboard config | yes | yes | user-authored |
| Domains, VPS hosts (trackers) | yes | yes | user-authored renewal data |
| Secrets (passwords, passphrases) | yes, separately | only in a password-encrypted backup | Keystore-bound; travels in its own encrypted section |
| Tab sessions | no | yes | restoring another device's open tabs is wrong |
| Audit log | no | yes | a local-device record of what happened on *this* device |
| Paste records (the My pastes list) | no | no | a device-local record of pastes this device created; the Cairnbin owner token and per-paste delete tokens are Keystore-bound and stay on the device |
| Sync state, shadows, tombstones, pending conflicts, sync log | no | no | sync machinery, not user data |
| Connectable hosts | no | no | derived lookup table, rebuilt from its source rows |

Settings preferences sync as one category object per category. Each object carries its values and a reserved `_defaultFields` array listing wire fields that still inherit `PreferenceRegistry` defaults; applying a listed field resets only its mapped registered key after applying that category's values. This keeps default/custom provenance atomic with the values during three-way merge. Older payloads without `_defaultFields` keep their existing apply-as-custom behavior. Keystore secrets and device-local preferences are never reset by this metadata.

New entity checklist: decide sync inclusion, then update
`SyncDataCollector`, `SyncDataApplier` and this matrix in the same commit.

### Hypervisor management
- Proxmox, XCP-ng (and Xen Orchestra), VMware, QEMU/libvirt (KVM) — list VMs/instances, start, stop, shutdown, reboot; snapshots on Proxmox, Xen Orchestra, VMware, and QEMU/libvirt (not on direct XCP-ng connections)
- QEMU/libvirt is managed over an SSH transport to the remote host — no libvirt TCP daemon needs to be exposed
- Built-in VNC console client for VM graphical consoles — consoles open as swipeable tabs next to terminal sessions
- SPICE console client for hypervisors that expose SPICE displays
- Opens virt-viewer `.vv` files and honors their advertised SPICE HTTP CONNECT proxy
- Proxmox VM console selection prefers SPICE, then VNC, then serial; unavailable console types fall through in that order
- Reusable hypervisor credential accounts (passwords, Proxmox/Xen Orchestra API tokens, or OCI API keys) shared across compatible profiles; secrets remain Keystore-only
- Proxmox (7 and later) supports API-token login and password login with a transient TOTP or recovery-key challenge. A password login's 2-hour ticket is renewed silently after 90 minutes by posting it back to Proxmox, which needs no second factor. Proxmox WebAuthn/passkey login is not supported; an account whose only second factor is a passkey gets a message saying to add a TOTP factor or use an API token
- A Proxmox API-token profile opens SPICE and VNC consoles with the `PVEAPIToken` header; serial (termproxy) consoles are unavailable for tokens because Proxmox cannot verify their ticket, and the token needs `VM.Console` on the guest (granted to the token itself when Privilege Separation is on)
- A Proxmox SPICE console connects through the HTTP proxy the spiceproxy reply returns; the ticket's host is a `pvespiceproxy:` token that is reachable only through that proxy
- Xen Orchestra supports a user-created API token for accounts protected by TOTP. Direct XCP-ng XAPI remains password-only; use Xen Orchestra when MFA is required
- VMware vCenter supports browser-based OIDC authorization-code login with PKCE and vCenter token exchange for identity providers configured with MFA
- QEMU/libvirt SSH connections support server-configured keyboard-interactive prompts, including PAM-backed OTP
- Hypervisor and console TLS stays encrypted; REST certificate validation is optional and off by default, console certificate checks are disabled, and no leaf-certificate pins or certificate-change prompts are used. SSH transports use the known-hosts host-key verifier for server identity
- OCI API key authentication (tenancy, user, region, fingerprint, optional compartment, private key — the private key is Keystore-only)

### Cloud provider management
- Manage SSH-accessible instances across DigitalOcean, Hetzner, Linode, Vultr, AWS EC2, Google Cloud Compute, Azure VMs, Oracle Cloud (OCI), Scaleway, UpCloud, and Hostinger
- All eleven providers expose the same feature surface — list instances, live state, power control, SSH connect — no provider gets a reduced experience
- Hostinger integration uses its public VPS API, which is currently beta; API changes or service-side availability can affect this provider independently of the app
- Live instance state (running / stopped / transitioning) with start/stop control
- Cloud account credentials must never be stored in the database
- No vendor SDKs embedded — all providers accessed via their REST APIs

### Container host management
- Portainer-class management of container hosts reached over the user's existing SSH connections — no host agent, no exposed engine API port required
- Four engines at full parity: Docker, Incus, Podman, and LXC/LXD. The engine is chosen from a dropdown when the host is added — order Docker (preselected default), Incus, Podman, LXC/LXD — and every screen adapts to the engine instead of hiding behind a Docker-only assumption
- Capability-driven UI: a concept an engine does not have is hidden, never shown empty. Docker and Podman get compose stacks and disk usage; Incus and LXC/LXD get snapshots plus dedicated profiles and projects tabs
- A Containers sub-tab, first under the Infra main tab ahead of Hypervisors and Cloud; adding a host mirrors the hypervisor add flow but authenticates over SSH only — link a saved SSH connection or enter a custom endpoint (address, port, username, auth via password/SSH key/saved identity); the host name is optional, defaulting to the connection name or endpoint hostname. Host pickers (new tab, pane group, port forward, dashboard add-hosts) hide a container host whose linked SSH connection or cloud instance is already in the list, so the same machine is not offered twice, and the Docker host picker and the hypervisor "Import from Existing Host" list hide machines that are already added. Deleting a host that other things link to first lists them in the confirmation and removes the linked Docker hosts, port forwards, pane group and dashboard entries with it; linked hypervisors are unlinked and kept
- Containers are a separate domain like hypervisors: custom-endpoint sessions and container exec tabs never appear in the active-sessions list, recents, connection stats, or session restore; custom-endpoint passwords are Keystore-only, never a database column
- Per-host view, tabs in order: Dashboard, Containers, Stacks, Images, Volumes, Networks. The dashboard is per host, and counts stack members even though the Containers list hides them — 3 standalone containers plus 2 stacks of 2 shows 2 stacks and 7 containers
- Containers: list, inspect, start/stop/restart/pause/kill/rename/remove, live-follow logs, live stats; enter any running container as a normal terminal tab via the engine's exec (shell auto-detected)
- Images (pull with progress, remove, prune), volumes, and networks on every engine
- The per-host dashboard shows an Updates count under Images (containers with a pending update) on engines that support image updates
- Compose stacks are paste-first: paste a complete compose file and it is saved to a per-host configurable remote directory (default `/srv/$USER/compose/{name}`) and run; up/down/pull/restart with per-service status; remote directories are created on demand
- Every stack action (up, down, pull, restart) runs as `composemgr --dir {dir} <verb>` when composemgr is installed on the host, otherwise through `docker compose` / `docker-compose`; action output shows the exact command selected. A stack that is down stays listed, found by scanning the host's compose base directory (`/srv/$USER/compose/{name}/(compose|docker-compose).(yml|yaml)`), so it can be edited and brought back up
- Single-container run configs: a form-based `run.yml` (mirroring `docker run` flags) per container under a second configurable remote directory (default `/srv/$USER/docker/{name}`), with a raw-YAML advanced toggle
- Hybrid transport, identical for every engine: the engine's REST API over an SSH forward of its unix socket when the server permits it, automatic fallback to the engine's CLI over SSH exec — every feature works on CLI-only hosts, with documented degradation (stats become polled)
- The socket path is auto-detected from the selected engine's known locations; a per-host override replaces it and also accepts `tcp://host:port` and `ssh://user@host`
- Socket forwarding requires sshd `AllowTcpForwarding yes` and `AllowStreamLocalForwarding yes`; a transport that cannot be established fails early with a blocking error card carrying an actionable remediation hint and a Retest action — never a silent permanent downgrade
- Container sessions are pooled per host: one SSH connection per host opened on demand, locked per host (parallel across hosts), LRU-capped at 16 open sessions, disconnected after 10 minutes idle, and dead sessions evicted with their relays closed — monitoring-only SSH connections are released with the session, user terminal connections never are
- App-driven, watchtower-style updates: periodic registry digest checks flag stale containers (notification + in-app badge); unattended pull+recreate is opt-in per policy and must preserve the container's configuration, with automatic rollback if the replacement fails
- Update settings have three tiers, most specific wins: global preferences, per-host overrides on the host row, and per-image / per-compose-stack overrides on the policy rows; every override is nullable and null inherits. Containers with no override are checked under the inherited settings. The check interval exists only at the host and global levels
- The update worker wakes hourly and checks each host when its own interval (default 12 hours) has elapsed, at most 2 hosts concurrently; it reaches a host through the UI session, an already-live connection, or a monitoring connection it dials itself for hosts linked to a saved connection
- A check cycle posts one notification for everything pending across all hosts (re-alerting only on something new, removed when nothing is pending) and one summary for unattended updates; both open the Container Updates page (drawer, Insights, above Stats), which lists pending updates by host with a live count badge, an Update button per row, an Update all per host, Check all now, and Update all (confirms once, then updates every pending unit in turn with live output: a compose project is updated once however many of its containers are listed; an update that finishes with exit 0 is an updated image and leaves the list, one that fails stays with its error, and a summary reports updated and failed counts). Updates require at least 1 GiB free on the host root filesystem; standalone containers stop before pulling the image, then start the replacement, while compose projects run down, pull, up. A failed standalone pull restarts the old container. Checks and updates on one host never run at the same time; the pending flag is per container, so a duplicate policy row can never leave an updated container listed. The notification and every count (page, dashboard, Updates tab) follow the same pending flags, which are cleared for containers that no longer exist. With no container hosts the worker does nothing.
- The Container Updates page shows one row per unit: a compose project under its name with the containers waiting, or one standalone container. The project of each container is recorded by the last check and stays on the device. Each host with more than one unit has its own Update all
- Compose-created containers (compose project label) are updated only through compose, as a whole project in its working directory: `composemgr --dir {dir} down; pull; up` when composemgr exists on the host, otherwise `docker compose` / `docker-compose` down, pull, up -d, with up always run after down. Standalone containers are updated only through the recreate flow; the two are never mixed. A compose project with no known directory is reported for manual update
- Docker Hub, image servers, and private registries (Basic/Bearer) supported; registry credentials are Keystore-only, never a database column, and can be verified against their registry from the editor and the entry menu
- Check all now confirms every pending update against its host: a pending update whose container no longer exists, or whose compose directory has been deleted, is dropped and the deleted stack is removed from the list; a stopped stack that still exists is kept. An update that cannot be confirmed is never left on the list: when a host cannot be connected to, its container list cannot be read, a container's check errors, the container does not exist, or (on a manual check) the device has no internet, the pending updates affected are removed and the Container Updates page and the toast say how many and why; a stopped container with a flag is re-checked like a running one. A manual check always runs, including under Battery Saver; only the scheduled check is skipped there
- A replacement container is verified by its healthcheck when it has one, waiting as long as that check needs (its start period, retries, interval and timeout; at least 90 seconds, at most 15 minutes), and by 30 seconds of uptime otherwise. A failed update shows the engine's own error, the container's exit code, the last healthcheck output and its last log lines. Recreating a standalone container keeps its TTY, open stdin and healthcheck. Every remote command runs with `/usr/local/bin`, `~/.local/bin` and the standard bin and sbin directories on its PATH
- The update dialog streams the command output as it arrives (compose down, pull and up line by line, one updating line per image layer during a pull) and ends with the full output and exit code

### Accessibility and UI
- TalkBack support with content descriptions on all interactive elements
- High-contrast terminal mode and large touch targets
- Full keyboard navigation
- 23 built-in terminal themes; user-created custom themes; dark/light/auto per OS preference
- Mobile-responsive; supports both phone and tablet layouts
- Swipe (glide) typing is not supported in terminal sessions: terminal tabs take raw key input from the keyboard (Ctrl, Esc, arrows), which keyboards such as Gboard answer by turning swipe typing off. This is a deliberate non-goal, documented under Known Limitations in the README
- Supported locales: English (default), German, Spanish, French — additional `values-xx/` folders added as translations arrive

### Issue reporting and pastes
- Diagnostics can be uploaded to a paste service for sharing: Cairnbin (default https://cb.pste.us, any Cairnbin server, recognised even when white-labelled), MicroBin, Lenpaste, Stikked, Pastebin, Hastebin, dpaste, 0x0.st-style and termbin services
- Cairnbin uploads keep and reuse the owner token the server issues (Keystore-only, one per server); a rejected token is dropped and the upload repeated without it so the server issues a new one
- When a service's built-in public server is down the upload falls back once to a Cairnbin fallback server (default cb.pste.us, changeable or switched off in settings, and required to run Cairnbin); a server the user configured themselves never falls back unless the user saved a fallback explicitly
- My pastes lists the pastes the device created with link, service, date and time; Cairnbin pastes, and Lenpaste-compatible pastes that return a delete token, can be deleted on the server from the list, and for every other service an entry only leaves the list. Refresh asks each Cairnbin server which pastes the owner token still lists. Server size limits are never hard-coded

### Automation and integrations
- Tasker/Locale plugin for launching connections from external apps
- Quick-connect home-screen widgets
- Tasker, widgets, and quick-connect all drive the same public intent surface, so third-party automation apps can launch connections too
- QR pairing for importing connection profiles from a Desktop or Web companion — the QR payload must be encrypted and useless without the user's passphrase

### Distribution constraints
- Update notification: once a day the app asks the GitHub releases API of its own repository whether a newer build exists on the channel it was installed from (devel follows the rolling `devel` release, beta follows `-beta` tags, stable follows `X.Y.Z` tags) and posts one notification per new version that opens the release page. It never downloads or installs anything, sends nothing but the standard `tabssh/{version}` User-Agent, can be switched off in Settings > General, and is absent from the `fdroidRelease` flavor, whose updates come from the F-Droid client.
- Manual update check: Settings > About > Version and the drawer's About dialog check the installed build's channel on demand. A newer build is offered with a Download button that opens the APK for the device's architecture (else the universal APK, else the release page) in the browser; the app never downloads or installs it and holds no install-packages permission. The `fdroidRelease` flavor opens its F-Droid page instead and contacts no release server.
- F-Droid compatible: no proprietary libraries, no analytics, reproducible build variant
- Zero telemetry by default; opt-in only
- Works fully offline (no cloud account required to use the app)
- No feature gating — all functionality available to all users

### Must be compatible with

Android is authoritative for every shared format below — Desktop and Web must
track it, never fork it. A PR that changes one of these without a matching
compatibility note here (and a heads-up to the sibling repos) is incomplete:

- `TABSSH_SYNC_V1` sync wire format with payload `formatVersion` 1 — AES-256-GCM + Argon2id key derivation
  with a self-describing KDF-parameter header; Desktop and Web read/write the
  same encrypted blob so a device can sync against any storage provider
  regardless of which app last wrote to it
- QR pairing payload — CBOR + AES-256-GCM + Argon2id; a QR generated by
  Desktop or Web must decode here unmodified, and vice versa
- Backup archive format — version 5, a ZIP whose first entry is
  `manifest.json`, then one `{"v":5,"items":[...]}` file per entity; older
  archive versions are rejected
- Room schema (currently v1) — Desktop's SQLite and Web's schema track
  Android's entity shapes and field set; schema version numbers are
  independent per platform but the fields must line up. Android v33 adds the
  device-local `paste_records` entity; paste records remain excluded from sync
  and backup as specified in the coverage matrix
- Built-in terminal theme catalogue (23 themes) — byte-identical theme
  definitions and exported theme JSON across all three
- SSH host key fingerprints — SHA-256 + emoji visual fingerprint format must
  render identically so a fingerprint verified on one platform is recognizable
  on another. Emoji form: the first 72 bits of the SHA-256 digest of the public
  key blob, 6 bits per emoji, most significant bit first, indexing the Matrix
  specification's 64-emoji SAS verification table; 12 emoji in two rows of six,
  each separated by a space
- Session recording/transcript format — interchangeable so a transcript
  captured on one platform is readable on the others

Compatibility notes:

- One-time reset (this release): Room starts at schema v1 with no historical
  migrations. Startup resets stale app data once, before WorkManager or Room
  reads it. It clears databases (including audit history), settings, Keystore
  entries, scheduled work, app-private and app-specific external files, and
  device-protected data; it preserves `ssl/`, `tor/` and `i2p/`. SAF exports
  and shared storage remain untouched. Users recreate their data and
  credentials. Backup v5 and sync `TABSSH_SYNC_V1` with payload `formatVersion`
  1 are the only accepted formats. No older format readers remain.

- While the project is under the AI.md No Migrations rule, schema changes
  require a reset cutoff update; numbered additive migrations resume only
  after the user declares a migration era at a named specification version.

### Notification channels
All channels are created in one `NotificationHelper`; ids are versioned and never change once shipped.

| Channel id | Importance | Purpose |
|---|---|---|
| `ssh_service_v2` | low | Foreground-service anchors while SSH/VNC sessions start or remain active; transient SSH and VNC keep-alive anchors have confirmed Stop actions |
| `file_transfer_v2` | low | Ongoing SFTP/SCP transfer progress |
| `errors_v2` | high | Connection errors |
| `ssh_silent_v3` | low | Ongoing per-tab session status with per-tab disconnect/cancel actions and a confirmed Disconnect All summary, never beeps |
| `ssh_alerts_v3` | high | Per-host connect/disconnect alert, only when the profile allows sound or vibration |
| `host_monitoring_v1` | high | Monitored host down and recovery |
| `host_metrics_v1` | default | CPU, memory, disk and load threshold alerts |
| `docker_updates_v1` | default | One alert for all pending container updates and one summary of unattended updates; the id keeps its `docker_` prefix so users keep their channel settings |
| `renewal_reminders_v1` | default | Domain and VPS renewal reminders |
| `app_updates_v1` | default | A newer build exists on the installed build's own release channel |
| `session_recording_v1` | low | Foreground anchor while a session recording runs |

### Foreground service lifetime
- SSH and graphical-session foreground work is counted by live or connecting tabs. Once the last tab completes, `SSHConnectionService` waits 31 seconds before stopping so the disconnected per-tab notification can finish its 30-second timeout. A new or connecting tab cancels that pending stop.
- The VNC keep-alive service stops immediately when its last opted-in session is removed; its periodic sweep also stops it when no eligible sessions remain. Session recording stops immediately when recording ends or setup fails.

### Trust boundaries
- Remote SSH/telnet hosts, hypervisor and cloud APIs, clipboard contents, QR payloads, imported config/bulk files, and user-supplied sync storage are all untrusted input
- The device keystore and the app's own encrypted storage are the only trusted secret stores
- verifySsl defaults to off on hypervisor profiles — an accepted, documented design decision to accommodate self-signed and rotating infrastructure certificates. TLS remains encrypted; SSH host identity is verified by the known-hosts host key. HTTPS-only endpoints do not get an identity check from a pinned leaf certificate
- Cleartext HTTP stays permitted in network_security_config.xml — an accepted, documented deviation from the AI.md PART 9 cleartext ban: hypervisor/cloud endpoints are user-configured and may be plain-http consoles on private LANs; blocking cleartext would break those setups

### Permission justifications
- Camera: QR pairing import only; declared optional (app fully works without it). Explain the use before requesting it, offer app settings after Android blocks another request, and leave pairing cancelled on denial.
- Notifications: per-session status entries and connection events. Request permission only when the user enables notifications in Settings > General; never prompt at startup, and keep notification features disabled with a clear message after denial.
- USE_BIOMETRIC / USE_FINGERPRINT: unlocking the app PIN lock and container
  secrets with the device's fingerprint/face/biometric enrollment
  (`SecurePasswordManager`, `SettingsActivity`), as an alternative to typing
  the PIN
- READ_EXTERNAL_STORAGE / WRITE_EXTERNAL_STORAGE (`maxSdkVersion=29`) /
  MANAGE_EXTERNAL_STORAGE: the local SFTP file browser needs unrestricted
  filesystem access to transfer files outside the app's sandbox; a
  file-manager-class exception under AI.md PART 2/5. Requested lazily only
  when SFTP browsing is opened, with an in-app rationale first; after
  permanent denial, link to app settings and keep the SAF folder picker usable
- WAKE_LOCK / ACCESS_WIFI_STATE: keep the CPU/WiFi radio awake for the
  duration of a persistent SSH/mosh/telnet session's foreground service so
  the connection does not drop under Doze/WiFi-sleep
- VIBRATE: haptic feedback on notification delivery
- com.termux.permission.RUN_COMMAND: real Mosh support delegates the mosh
  client binary invocation to the Termux:API app via `RUN_COMMAND`; the user
  must separately grant it in Termux and enable
  `allow-external-apps=true` in `~/.termux/termux.properties`
- RECEIVE_BOOT_COMPLETED: `MonitoringBootReceiver` re-registers host
  monitoring, renewal reminders, container-update checks, app-update checks
  and periodic sync after a reboot or app update, since some OEM ROMs wipe the
  WorkManager DB; each scheduler honors its saved enable preferences
- REQUEST_IGNORE_BATTERY_OPTIMIZATIONS: places the app in the
  "unrestricted" App Standby bucket so Doze does not defer background host
  monitoring beyond maintenance windows; the user is shown an in-app
  rationale before the system prompt
- io.github.tabssh.permission.TASKER (self-declared, `signature` protection
  level): scopes the Tasker/Locale plugin's fire receiver
  (`LocaleFireReceiver`) to same-signing-key callers only; third-party
  automation apps use the separate `com.twofortyfouram` Locale plugin
  protocol instead, which needs no permission of its own
- Foreground service (`dataSync`): keeps active SSH/mosh sessions, their port
  forwards, and opted-in VNC sessions alive while backgrounded. Android's
  `dataSync` foreground-service time limit applies on platform versions and
  target SDKs that enforce it; the app uses the type assigned to live
  connections in AI.md PART 8 and does not promise a session beyond that limit.
- Foreground service (media projection): required by API 34+ to keep an
  active session video recording capturing while the app is backgrounded;
  the system's own screen-capture consent dialog is always shown before
  recording starts — the permission only lets an already-consented capture
  keep running as a foreground service
- INTERNET / ACCESS_NETWORK_STATE: connect to user-configured SSH, telnet,
  mosh, hypervisor and cloud endpoints, and observe connectivity changes for
  network-aware UI; the app makes no network request on first launch
- FOREGROUND_SERVICE / FOREGROUND_SERVICE_DATA_SYNC: required by Android to
  run the active SSH, mosh and opted-in VNC sessions above
- FOREGROUND_SERVICE_MEDIA_PROJECTION: required by Android to run the
  consented session video recorder above

### What the app must never do
- Store raw passwords or PEM keys in the Room database
- Embed cloud provider SDKs or require a cloud account for sync
- Include analytics, crash reporting SDKs, or tracking pixels without explicit user opt-in
- Require network access on first launch

### Canonical user flows

#### First launch and connect to an SSH host

1. Launch TabSSH. The app does not require network access, a setup wizard, or a notification permission prompt; it opens the configured startup destination, which defaults to Connections.
2. In Connections, tap Add, enter the host and the required connection details, and save the profile.
3. Tap the saved profile to connect. On a first connection, review the SSH host key and accept it to continue.
4. TabSSH opens the live session in a terminal tab. The user can return to the host list and open additional profiles in separate tabs.

#### Manage terminal tabs and pane sessions

1. Open saved SSH, Telnet or Mosh hosts to create independent terminal tabs; switching tabs changes the visible session while other sessions remain connected.
2. Open a pane group to connect its members into one tiled tab. Tap a tile to focus it, or close a tile to disconnect and remove only that member; remaining tiles expand to fill the grid.
3. Close a regular terminal tab to disconnect its session and finish its transcript or cast recording. Close a pane group and choose Disconnect All to close every member, or Keep Running in Background to park the group while its sessions remain connected.
4. Reopen a parked pane group from its saved pane-group entry; TabSSH reattaches to the existing sessions instead of dialing them again. If the terminal activity is recreated while sessions remain open, the application-scoped tab manager retains those sessions and their terminal state.

#### Add an Oracle Cloud account

1. Open Infra → Cloud, add an account, and select Oracle Cloud (OCI).
2. Enter the account name, tenancy OCID, user OCID, API-key fingerprint, and region. The user may import tenancy, user, fingerprint, and region from an OCI config file, and import the RSA private key from a separate file; compartment and key passphrase are optional.
3. Save the account. The account appears in Cloud Accounts and can be selected to load its instances.

#### Export a backup

1. Open Settings → Import / Export and choose Export Backup.
2. Choose the destination and filename in the Android document picker.
3. Choose an unencrypted export or a password-protected export. The unencrypted warning explains that credentials are excluded; a password-protected export requires entering and confirming a backup password.
4. TabSSH writes the backup and reports whether the export succeeded.

#### Restore a backup

1. Open Settings → Import / Export and choose Import Backup.
2. Choose a backup file in the Android document picker.
3. Choose Merge or Replace. Merge is selected by default; Replace clears the included data domains before restoring them.
4. TabSSH validates the backup before restoring its data. For a password-protected backup, enter its password when prompted.
5. TabSSH reports the restored item counts or the validation, password, or per-domain errors.

#### Pair from desktop

1. Choose Pair from desktop. TabSSH explains that camera access is used to scan the pairing QR code before requesting it.
2. Scan the QR code and enter the six-digit pairing code shown on the desktop.
3. Review the connections, groups, and identities in the import preview, then confirm to import them.
4. If camera access is denied, pairing ends without importing data. After Android blocks another request, TabSSH offers app settings; the user can cancel pairing instead.

### UI components

The project builds on Material 3 components and defines these of its own (all in `ui.views`):

| Component | View | Variants and states |
|-----------|------|---------------------|
| `TerminalView` | custom view | the terminal screen of SSH, telnet and mosh sessions; selection mode, block selection, search highlights, link underlines |
| `VncView`, `SpiceView` | custom view | the framebuffer screen of VNC and SPICE sessions |
| `PanesGridView` | custom view | a grid of live terminal panes; focused, disconnected |
| `SparklineView`, `PerformanceOverlayView` | custom view | host metric charts |
| `PaletteDialog` | dialog | the command and host picker |
| `ContentWidthScrollView`, `ContentWidthNestedScrollView`, `ContentWidthFrameLayout`, `ContentWidthLinearLayout` | layout | a content block limited to one width token and centered |
| `ContentWidthRecyclerView` | list | a list limited to one width token, centered, a grid of the window's column count |
| `ColumnsLayout` | layout | form sections in one column, two from the expanded width; an editor first and its options after, side by side from the expanded width |

Screens that deliberately use the whole window: the terminal (`activity_tab_terminal`), the SFTP dual pane (`activity_sftp`) and the two pager hosts (`activity_main`, `activity_tabssh_scaffold`). Dialogs take their width from the dialog window. Every other activity layout uses a width view or `ColumnsLayout`; `ScreenLayoutBySizeClassTest` checks each at the compact, medium, expanded and large widths in light, dark, right-to-left and at font scale 2.0. List and filter choices (sort, filter, last tab) are saved in the preferences, so they survive rotation and process death.

Screen kinds ("Layouts by size class"): content width tokens `content_xs` 448 dp, `content_sm` 640 dp, `content_md` 896 dp, `content_lg` 1152 dp and `content_xl` 1400 dp; columns per window width `list_columns`, `panel_columns` and `form_columns`.

| Kind | Screens |
|------|---------|
| Credential or one-purpose form | PinLock, DeviceUnlock, ConfirmDisconnect, LocaleEdit, WidgetConfig, ImportFromQr, VMwareOAuth |
| Settings form | ConnectionEdit, ContainerHostEdit, HypervisorEdit, NetworkRouteEdit, PortForwardEdit, DomainEdit, VpsHostEdit, VncHostEdit, SyncSettings, ImportExport, KeyboardCustomization, ThemeEditor, Settings |
| Editor or composer | ComposeEditor, RunConfigEditor, RemoteFileEditor, SingleContainerConfigEditor |
| List or results | CloudAccountManager, GroupManagement, SnippetManager, DomainTracker, VpsTracker, LibvirtManager, OciManager, ProxmoxManager, VMwareManager, XCPNGManager, ContainerHostManager, ConnectionHistory, MyPastes, KnownHosts, UpdatesOverview, Recordings, PortForwarding, ClusterCommand |
| Data or detail | AuditLogViewer, LogViewer, SyncLog, StackLogs, SFTP, ContainerDetail, StackDetail, Stats, HostDetail |
| Content | WhatsNew, CrashReport |
| Panels | MultiHostDashboard, Main |
| Terminal and framebuffer | TabTerminal (the session screen: full window, no content width) |

### Preferences

One row per preference key. The wrapper keeps each key's type and default once, in `PreferenceRegistry`; the typed getters of `PreferenceManager` and the `WrapperPreferenceDataStore` adapter that every settings screen is bound to (`SettingsActivity.kt`, set before `setPreferencesFromResource`) read from it, and the preference XML (`res/xml/preferences_*.xml`) carries no `android:defaultValue`. The wrapper test (`PreferenceDefaultsTest`) asserts that the registry holds exactly the keys listed here with the listed type and default, that every wrapper getter returns the default listed here on a fresh install, that the preference XML has no `android:defaultValue`, and that no screen has a key that is missing here. Every key follows the `{section}.{key}` scheme. `app.spec_version` records the current AI.md title version as required by PART 5, using `BuildConfig.TABSSH_SPEC_VERSION`; a reached SPEC reset cutoff is applied at first run and reset. Unknown keys are removed from the settings store when the wrapper loads it. From here on a shipped key is never renamed (AI.md PART 5).

| Key | Type | Default | Wrapper getter | Description |
|-----|------|---------|----------------|-------------|
| `a11y.high_contrast` | Boolean | `false` | `isHighContrastMode` | high contrast mode |
| `a11y.large_touch_targets` | Boolean | `false` | `isLargeTouchTargets` | large touch targets |
| `a11y.screen_reader` | Boolean | `false` | `isScreenReaderEnabled` | screen reader enabled |
| `app.last_modified` | Long | `0` | `getPreferencesLastModified` | time the preferences last changed, used by sync |
| `app.spec_version` | String | `BuildConfig.TABSSH_SPEC_VERSION` | - | AI.md specification version used by the startup reset check |
| `asciinema.server_url` | String | `https://asciinema.org` | `getAsciinemaServerUrl` | Asciinema Server |
| `audit.commands` | Boolean | `true` | `isAuditLogCommandsEnabled` | audit log commands enabled |
| `audit.enabled` | Boolean | `false` | `isAuditLogEnabled` | audit log enabled |
| `audit.max_age_days` | Int | `30` | `getAuditLogMaxAgeDays` | audit log max age days |
| `audit.max_size_mb` | Int | `100` | `getAuditLogMaxSizeMb` | audit log max size mb |
| `audit.output` | Boolean | `false` | `isAuditLogOutputEnabled` | audit log output enabled |
| `cluster.max_concurrent` | Int | `10` | `getClusterMaxConcurrent` | hosts a cluster command runs on at once |
| `cluster.timeout` | Long | `60000` | `getClusterTimeoutMs` | cluster command timeout in milliseconds |
| `container.update_auto_apply` | Boolean | `false` | `isContainerAutoApplyEnabled` | container auto apply enabled |
| `container.update_check_enabled` | Boolean | `true` | `isContainerUpdateCheckEnabled` | container update check enabled |
| `container.update_interval_hours` | String | `12` | `getContainerUpdateIntervalHours` | Check interval |
| `kbd.bar_show_with_hardware` | Boolean | `false` | `isKeyboardBarShownWithHardware` | show custom key bar with a hardware keyboard |
| `kbd.bar_visible` | Boolean | `true` | `isKeyboardBarVisible` | custom key bar visible |
| `kbd.layout_customized` | Boolean | `false` | `isKeyboardLayoutCustomized` | keyboard layout customized |
| `kbd.layout_version` | Int | `0` | `getKeyboardLayoutVersion` | keyboard layout version |
| `kbd.layout` | String | `` | - | custom keyboard layout (JSON) |
| `kbd.row_count` | String | `3` | `getKeyboardRowCount` | Keyboard Rows |
| `lock.enabled` | Boolean | `false` | `isAppLockEnabled` | app lock enabled |
| `lock.pin_hash` | String | `` | `getAppLockPinHash` | app lock PIN, stored only as a SHA-256 hash |
| `log.debug_level` | String | `debug` | `getDebugLogLevel` | debug log level |
| `log.debug` | Boolean | `BuildConfig.DEBUG_LOG` | `isDebugLoggingEnabled` | debug logging enabled |
| `log.host_max_size_mb` | Int | `1` | `getHostLogMaxSizeMb` | host log max size mb |
| `log.host` | Boolean | `false` | `isHostLoggingEnabled` | host logging enabled |
| `log.keystroke_bytes` | Boolean | `false` | `isLogKeystrokeBytesEnabled` | log keystroke bytes enabled |
| `mon.alert_cooldown_minutes` | Int | `60` | `getMonitoringAlertCooldownMinutes` | monitoring alert cooldown minutes |
| `mon.default_cpu_threshold` | Int | `85` | `getMonitoringDefaultCpuThreshold` | monitoring default cpu threshold |
| `mon.default_disk_threshold` | Int | `80` | `getMonitoringDefaultDiskThreshold` | monitoring default disk threshold |
| `mon.default_memory_threshold` | Int | `90` | `getMonitoringDefaultMemoryThreshold` | monitoring default memory threshold |
| `mon.enabled` | Boolean | `true` | `isMonitoringEnabled` | monitoring enabled |
| `mon.notifications_enabled` | Boolean | `true` | `isMonitoringNotificationsEnabled` | Monitoring notifications |
| `mon.notify_down` | Boolean | `true` | `isMonitoringNotifyDownEnabled` | monitoring notify down enabled |
| `mon.notify_recovery` | Boolean | `true` | `isMonitoringNotifyRecoveryEnabled` | monitoring notify recovery enabled |
| `mon.run_in_battery_saver` | Boolean | `false` | `isMonitoringRunInBatterySaverEnabled` | monitoring run in battery saver enabled |
| `mux.prefix_herdr` | String | `C-b` | `getHerdrPrefix` | Herdr prefix |
| `mux.prefix_screen` | String | `C-x` | `getScreenPrefix` | screen prefix |
| `mux.prefix_tmux` | String | `C-Space` | `getTmuxPrefix` | tmux prefix |
| `mux.prefix_zellij` | String | `C-Space` | `getZellijPrefix` | zellij prefix |
| `mux.type` | String | `tmux` | `getGestureMultiplexerType` | Default Multiplexer |
| `net.default_route` | String | `` | - | id of the default network route |
| `notif.connection` | Boolean | `true` | `showConnectionNotifications` | Connection Notifications |
| `notif.enabled` | Boolean | `true` | `areNotificationsEnabled` | are notifications enabled |
| `notif.permission_requested` | Boolean | `false` | `wasNotificationPermissionRequested` | local runtime state used to offer system settings after notification permission denial; not synced or backed up |
| `notif.error` | Boolean | `true` | `showErrorNotifications` | Error Notifications |
| `notif.file_transfer` | Boolean | `true` | `showFileTransferNotifications` | File Transfer Notifications |
| `notif.vibrate` | Boolean | `true` | `isNotificationVibrateEnabled` | Vibrate |
| `pairing.camera_permission_requested` | Boolean | `false` | `wasPairingCameraPermissionRequested` | local runtime state for permanent camera denial handling; not synced or backed up |
| `paste.auto_url` | String | `https://pste.us` | `getPasteAutoUrl` | Autodetect Server |
| `paste.cairnbin_url` | String | `https://cb.pste.us` | `getPasteCairnbinUrl` | Cairnbin Server |
| `paste.dpaste_url` | String | `https://dpaste.org` | `getPasteDpasteUrl` | dpaste Server |
| `paste.fallback_url` | String | `https://cb.pste.us` | `getPasteFallbackUrl` | Fallback paste server |
| `paste.hastebin_url` | String | `https://hb.pste.us` | `getPasteHastebinUrl` | Hastebin Server |
| `paste.lenpaste_url` | String | `https://lp.pste.us` | `getPasteLenpasteUrl` | Lenpaste Server |
| `paste.microbin_url` | String | `https://mb.pste.us` | `getPasteMicrobinUrl` | MicroBin Server |
| `paste.nullpointer_url` | String | `https://0x0.pste.us` | `getPasteNullpointerUrl` | 0x0 Server (0x0.st style) |
| `paste.pastebin_api_key` | String | `` | - | Pastebin API key (the value is kept in the Keystore-backed store under the alias `pastebin_api_key`, never in preferences) |
| `paste.pastebin_url` | String | `https://pastebin.com` | `getPastebinUrl` | Pastebin Server |
| `paste.service` | String | `auto` | `getPasteService` | Paste Service |
| `paste.stikked_url` | String | `https://stikked.pste.us` | `getPasteStikkedUrl` | Stikked Server |
| `paste.termbin_url` | String | `termbin.com:9999` | `getPasteTermbinUrl` | termbin Server (host:port) |
| `rec.auto_transcript` | Boolean | `false` | `isAutoRecordSessions` | Auto-Transcript Sessions |
| `rec.include_cast` | Boolean | `false` | `isVideoRecordingIncludeCastByDefault` | Include Terminal Cast by Default |
| `rec.video_quality` | String | `medium` | `getVideoRecordingQuality` | Video Recording Quality |
| `renewal.reminders` | Boolean | `true` | `isRenewalRemindersEnabled` | Domain & VPS renewal reminders |
| `security.autolock_background` | Boolean | `false` | `isAutoLockOnBackground` | auto lock on background |
| `security.autolock_timeout` | Int | `300` | `getAutoLockTimeout` | auto lock timeout |
| `security.biometric` | Boolean | `false` | `isRequireBiometricForSensitive` | require biometric for sensitive |
| `security.clipboard_clear` | Int | `0` | `getClearClipboardTimeout` | clear clipboard timeout |
| `security.lock_timeout` | String | `300` | `getSecurityLockTimeoutSec` | Lock Timeout |
| `security.lock` | Boolean | `false` | `isSecurityLockEnabled` | Security Lock |
| `security.password_storage` | String | `encrypted` | `getPasswordStorageLevel` | password storage level |
| `security.screenshots` | String | `limited (disabled when the old Prevent screenshots switch was on)` | - | Screenshots |
| `security.strict_host_key` | Boolean | `true` | `isStrictHostKeyChecking` | strict host key checking |
| `sftp.local_tree_uri` | String | `` | - | SAF tree of the local SFTP pane |
| `sftp.legacy_permission_requested` | Boolean | `false` | `wasSftpLegacyPermissionRequested` | local runtime state for legacy storage permission denial handling; not synced or backed up |
| `sftp.open_size_limit_mb` | Int | `20` | `getFileOpenSizeLimitMb` | file open size limit mb |
| `ssh.agent_forwarding` | Boolean | `false` | `isAgentForwardingDefault` | agent forwarding default |
| `ssh.auto_reconnect` | Boolean | `true` | `isAutoReconnect` | auto reconnect |
| `ssh.compression` | Boolean | `true` | `isCompressionEnabled` | compression enabled |
| `ssh.connect_timeout` | Int | `15` | `getConnectTimeout` | connect timeout |
| `ssh.default_port` | Int | `22` | `getDefaultPort` | default port |
| `ssh.default_username` | String | `root` | `getDefaultUsername` | default username |
| `ssh.port_knock` | Boolean | `false` | `isPortKnockEnabledDefault` | Enable Port Knocking by Default |
| `ssh.server_alive_interval` | Int | `60` | `getServerAliveIntervalSec` | server alive interval sec |
| `ssh.x11_forwarding` | Boolean | `false` | `isX11ForwardingDefault` | x11 forwarding default |
| `sync.enabled` | Boolean | `false` | `isSyncEnabled` | sync enabled |
| `sync.frequency` | String | `1h` | `getSyncFrequency` | sync frequency |
| `sync.items.certificates` | Boolean | `true` | `isSyncCertificatesEnabled` | sync certificates |
| `sync.items.cloud_accounts` | Boolean | `true` | `isSyncCloudAccountsEnabled` | sync cloud accounts |
| `sync.items.connections` | Boolean | `true` | `isSyncConnectionsEnabled` | sync connections |
| `sync.items.containers` | Boolean | `true` | `isSyncContainersEnabled` | sync containers |
| `sync.items.dashboard` | Boolean | `false` | `isSyncDashboardEnabled` | sync dashboard |
| `sync.items.domains` | Boolean | `true` | `isSyncDomainsEnabled` | sync domains |
| `sync.items.groups` | Boolean | `true` | `isSyncGroupsEnabled` | sync groups |
| `sync.items.host_keys` | Boolean | `true` | `isSyncHostKeysEnabled` | sync host keys |
| `sync.items.hypervisor_accounts` | Boolean | `true` | `isSyncHypervisorAccountsEnabled` | sync hypervisor accounts |
| `sync.items.hypervisors` | Boolean | `true` | `isSyncHypervisorsEnabled` | sync hypervisors |
| `sync.items.identities` | Boolean | `true` | `isSyncIdentitiesEnabled` | sync identities |
| `sync.items.keys` | Boolean | `true` | `isSyncKeysEnabled` | sync keys |
| `sync.items.macros` | Boolean | `true` | `isSyncMacrosEnabled` | sync macros |
| `sync.items.monitor_slots` | Boolean | `true` | `isSyncMonitorSlotsEnabled` | sync monitor slots |
| `sync.items.network_routes` | Boolean | `true` | `isSyncNetworkRoutesEnabled` | sync network routes |
| `sync.items.pane_groups` | Boolean | `true` | `isSyncPaneGroupsEnabled` | sync pane groups |
| `sync.items.port_forwards` | Boolean | `true` | `isSyncPortForwardsEnabled` | sync port forwards |
| `sync.items.settings` | Boolean | `true` | `isSyncSettingsEnabled` | sync settings |
| `sync.items.snippets` | Boolean | `true` | `isSyncSnippetsEnabled` | sync snippets |
| `sync.items.telnet_hosts` | Boolean | `true` | `isSyncTelnetHostsEnabled` | sync telnet hosts |
| `sync.items.themes` | Boolean | `true` | `isSyncThemesEnabled` | sync themes |
| `sync.items.vnc_hosts` | Boolean | `true` | `isSyncVncHostsEnabled` | sync vnc hosts |
| `sync.items.vnc_identities` | Boolean | `true` | `isSyncVncIdentitiesEnabled` | sync vnc identities |
| `sync.items.vps_hosts` | Boolean | `true` | `isSyncVpsHostsEnabled` | sync vps hosts |
| `sync.items.workspaces` | Boolean | `true` | `isSyncWorkspacesEnabled` | sync workspaces |
| `sync.last_time` | Long | `0` | `getLastSyncTime` | time of the last sync |
| `sync.log_max_age_days` | Int | `30` | `getSyncLogMaxAgeDays` | sync log max age days |
| `sync.on_change` | Boolean | `true` | `isSyncOnChangeEnabled` | sync when data changes |
| `sync.wifi_only` | Boolean | `false` | `isSyncWifiOnly` | sync on Wi-Fi only |
| `tasker.allowed_connections` | StringSet | `[]` | `getTaskerAllowedConnections` | Allowed Connections |
| `tasker.command_timeout` | Int | `30000` | `getTaskerCommandTimeoutMs` | tasker command timeout ms |
| `tasker.enabled` | Boolean | `false` | `isTaskerEnabled` | tasker enabled |
| `tasker.include_output` | Boolean | `false` | `isTaskerIncludeOutputEnabled` | tasker include output enabled |
| `tasker.log_events` | Boolean | `true` | `isTaskerLogEventsEnabled` | tasker log events enabled |
| `tasker.require_unlock` | Boolean | `false` | `isTaskerRequireUnlockEnabled` | tasker require unlock enabled |
| `terminal.bell_vibrate` | Boolean | `true` | `isBellVibrate` | bell vibrate |
| `terminal.bell_visual` | Boolean | `true` | `isBellVisual` | bell visual |
| `terminal.bell` | Boolean | `true` | `isBellNotificationEnabled` | bell notification enabled |
| `terminal.copy_on_select` | Boolean | `true` | `isCopyOnSelect` | copy on select |
| `terminal.cursor_blink` | Boolean | `true` | `isCursorBlinkEnabled` | cursor blink enabled |
| `terminal.cursor_style` | String | `bar` | `getCursorStyle` | cursor style |
| `terminal.detect_urls` | Boolean | `true` | `isDetectUrls` | Detect URLs |
| `terminal.font_size` | Int | `14` | `getFontSizeSp` | Font Size |
| `terminal.font` | String | `hack_nerd` | `getFontFamily` | font family |
| `terminal.line_spacing` | Int | `120` | `getLineSpacingPercent` | Line Spacing |
| `terminal.performance_overlay` | Boolean | `false` | `isShowPerformanceOverlay` | Show Performance Overlay |
| `terminal.reverse_scroll` | Boolean | `false` | `isReverseScrollDirection` | reverse scroll direction |
| `terminal.scrollback` | Int | `-1` | `getScrollbackLines` | scrollback lines |
| `terminal.theme` | String | `dracula` | `getTheme` | theme |
| `terminal.volume_keys` | String | `font_size` | `getVolumeKeysAction` | Volume Key Action |
| `terminal.wheel_lines_per_notch` | Int | `3` | `getWheelLinesPerNotch` | wheel lines per notch |
| `terminal.word_wrap` | Boolean | `true` | `isWordWrap` | word wrap |
| `ui.bottom_nav` | Boolean | `false` | `isShowBottomNav` | Show bottom nav bar |
| `ui.confirm_exit` | Boolean | `false` | `isConfirmExit` | Confirm on exit |
| `ui.confirm_tab_close` | Boolean | `true` | `isConfirmTabClose` | confirm tab close |
| `ui.dynamic_colors` | Boolean | `false` | `isDynamicColors` | dynamic colors (disabled; `dynamic_color: no`) |
| `ui.fullscreen_mode` | Boolean | `false` | `isFullscreenMode` | fullscreen mode |
| `ui.keep_screen_on` | Boolean | `false` | `isKeepScreenOn` | keep screen on |
| `ui.language` | String | `en` | `getLanguage` | language |
| `update.check_enabled` | Boolean | `true` | `isAppUpdateCheckEnabled` | notify when a newer build exists on the installed channel (not in the F-Droid flavor) |
| `ui.last_auth_sub_tab_index` | Int | `0` | `getLastAuthSubTab` | last Auth sub-tab (runtime state) |
| `ui.last_backgrounded_at` | Long | `0` | `getLastBackgroundedAt` | time the app last went to the background (runtime state) |
| `ui.last_hosts_sub_tab_key` | String | `null` | `getLastHostsSubTab` | last Hosts sub-tab (runtime state) |
| `ui.last_infra_sub_tab_index` | Int | `0` | `getLastInfraSubTab` | last Infra sub-tab (runtime state) |
| `ui.last_main_tab_index` | Int | `0` | - | last main tab shown |
| `ui.last_performance_connection` | String | `null` | `getLastPerformanceConnectionId` | last Performance connection (runtime state) |
| `ui.max_tabs` | Int | `20` | `getMaxTabs` | max tabs |
| `ui.startup` | String | `connections` | `getStartupBehavior` | startup behavior |
| `ui.swipe_edge_dp` | String | `96` | `getTabSwipeEdgeDp` | Tab Swipe Edge Zone |
| `ui.swipe_tabs` | Boolean | `true` | `isSwipeBetweenTabs` | Swipe Between Tabs |
| `ui.theme` | String | `dark` | `getAppTheme` | app theme |

### Release

- Keystore escrow: no production keystore file exists in the repo or on any dev machine (AI.md PART 13). It is escrowed as the `KEYSTORE_BASE64` + `KEYSTORE_PASSWORD` (and optional `KEY_PASSWORD`) repo secrets under Settings > Secrets and Variables > Actions; every release channel hard-fails with an actionable error if either required secret is missing, with no ephemeral/generated fallback keystore ever produced.
- Release cadence: `stable` is on-demand, triggered by pushing a `vX.Y.Z`, `VX.Y.Z` or `X.Y.Z` tag; `beta` is on-demand, triggered by pushing a `-beta` tag (`YYYYMMDDHHMMSS-beta` or `X.Y.Z-beta`, created by the maintainer; there is no beta branch); `devel` runs daily on a schedule plus on every push to `main`, with its rolling `devel` tag/release deleted and recreated each run.
- No ACRA-style crash-reporting endpoint is configured — crash reporting stays the AI.md PART 2 default (on-device log + user-triggered export) per the "no analytics/crash-reporting SDK without opt-in" constraint above.

### Accepted design decisions

- Container engine unix-socket forwarding uses the SSH library's native
  `direct-streamlocal@openssh.com` support (no custom protocol code) —
  verified working end-to-end against a real sshd on 2026-08-07. The server
  must allow both TCP and stream-local forwarding; the server reports a
  denial only generically, so the app maps that failure to an actionable
  sshd-configuration hint rather than showing a raw error.
