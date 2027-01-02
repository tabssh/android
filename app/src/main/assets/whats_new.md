# What's New

- **Breaking one-time data reset.** Existing app data, including profiles, preferences, databases, audit history, credentials and Keystore entries, is cleared once. Recreate your profiles, identities, keys, accounts, settings and credentials. `ssl/`, `tor/` and `i2p/` are kept; exports and SAF-selected files are untouched. Older backups and sync packages cannot restore this data; use backup v5 and `TABSSH_SYNC_V1` with payload `formatVersion` 1 for new data.
- Saved connections now follow changed global defaults until you customize a field. Settings show Default or Custom and provide reset actions.
- Terminal reverse-wrap follows DECSET 45 while preserving the existing enabled default; hosts can disable it with DECSET 45 reset.
- Google Cloud restart waits for shutdown to complete instead of failing while the instance is still transitioning.
- Periodic host checks, renewal reminders, container updates, app updates and sync recover after a reboot or app update.
- Notification permission is requested when you enable notifications in Settings > General, not when TabSSH starts.
- If Android permanently blocks local file access, TabSSH offers a link to app settings and keeps the folder picker available.
- QR pairing explains its camera request and offers app settings after Android blocks it.
- Background SSH and VNC session services can be stopped from their notifications after confirmation.
- Session notifications can cancel a connection attempt or disconnect all sessions after confirmation.
- Proxmox running guests now have a separate graceful shutdown action; Stop remains a confirmed hard power-off.
- OCI instance refresh failures now show an error and retry path instead of an empty list.
- Proxmox and Xen Orchestra snapshot failures now show an error and retry path instead of an empty list.
- Cloud providers with a malformed inventory response now show an error and retry action instead of an empty account.
- Cloud power and restart failures now offer Retry, and provider resource IDs cannot alter request URL paths.
- VNC connect and host-delete errors now offer Retry without showing raw technical details.
- Import, export, sync, and log failures now use localized inline, dialog, or Snackbar messages without exposing exception details.
- Success and error feedback stays visible in the screen as Snackbars, inline messages, or dialogs instead of disappearing Toast popups.
- Performance monitoring and virt-viewer connection errors also offer Retry without exposing exception details.
- Identity creation and password edits now report when secure password storage fails instead of showing a success message.
## Wave 81 — updates, dashboard and reliability

- Pasting several lines keeps them as copied; where they would run as commands you see them first. Long links cut at the screen edge copy unbroken.
- The application log and audit log screens open again instead of closing the app.
- Cluster Commands no longer draws its empty message over the form.
- Updated the underlying libraries, including the cryptography library.
- Login with an OpenSSH certificate now works, and the SSH library has a security update.
- Messages from container hosts, cloud providers, hypervisors, VNC and connection files are now translated into German, Spanish and French.
- Host keys now show 12 emoji under the SHA-256 fingerprint, so you can compare a server's key between devices at a glance.
- You can check for a new version yourself: Settings > About > Version, or About in the drawer. If there is one, Download opens it in your browser. The F-Droid build opens its F-Droid page instead.
- Container Updates groups a compose stack under its name, updated as one unit, and each host has its own Update all button. Stacks group after the next update check.
- On wide screens the Multi-Host Dashboard gives every group header a full row, the group numbers are spaced properly, usage bars lost their stray end dot, and New Group shrinks while you scroll down.
- Restoring a backup by merge no longer overwrites saved passwords and keys, and anything that could not be restored is listed.
- Fingerprint or face unlock stays off until you turn it on.
- Remote commands, composemgr and multi-host commands now get a terminal; a command that stops at a password prompt ends with an explanation, and a failed command is no longer shown as successful.
- Sync runs far less often, no longer reverts a change after a failed upload, and keeps the newer password or token.
- VNC desktops resize to the screen, Proxmox consoles no longer reconnect after a normal close, and pasting non-English text into them works.
- A connection the server resets is retried once, a dead IPv6 address no longer slows connecting, and a lost connection is no longer reported as a wrong password.
- A paste without a title is named after the app, version and date, and runs of empty lines are trimmed. A failed upload can fall back to cb.pste.us.
- Icons on dark toolbars are visible again, the terminal no longer turns grey, and a hardware keyboard no longer washes lists grey.
- More messages are translated into German, Spanish and French: connection, backup, restore, key, file transfer, Mosh, paste and sync errors.
- Multi-host command output shows progress bars as their final line, and long commands are no longer flagged by a 1000-character counter.
- About > License now opens inside the app and covers every bundled library, font and color theme. The app is GPL-3.0-or-later; its source stays MIT.
- A copied paste server token is hidden from clipboard previews and cleared like a copied password.
- Debug logs are readable again and no longer show server addresses in line labels.

## Wave 80 — container updates, trackers, and polish

- Sync no longer re-runs itself every 40 seconds, deleted hosts no longer leave monitor slots behind, and the tab rows and paste dialog no longer cut text off.
- Text selected in a pane can be copied, and the paste menu in the issue reporter lets you edit the server address right there.
- A daily check tells you when a newer build exists on the channel you installed from (devel, beta or stable); the notification opens the release page, and Settings > General can turn it off. The F-Droid build leaves updates to F-Droid.
- The performance overlay shows memory and network in plain units with translated labels.
- Lists share one filter: a sheet on phones, a row of chips on wider screens, and it survives rotation.
- Settings show two panes on wide screens, and cluster command output scrolls in a bounded box with a full-screen button.
- The System update snippet no longer stops on config-file prompts and keeps your local changes.
- Container updates no longer fail on slow healthchecks and now say why they failed. The new container gets as long as its own healthcheck needs, a failure shows the engine's error, exit code, last healthcheck output and last log lines, and recreated containers keep their TTY and healthcheck. Commands run on your hosts now find `docker` and `composemgr` in `/usr/local/bin` and `~/.local/bin`.
- Cluster Commands now use each host's current jump host, route and identity, and a failed connect shows the real error.
- The biometric and Debug Log switches in Settings now show the state the app actually uses.
- Changing the hypervisor type now changes the port, sign-in choices and fields; screens are centered with a sensible width on tablets, lists use more columns on wide windows, and edit forms use two columns.
- New colors: one shared palette in light and dark, with every text and border pair checked for contrast; app bars, tabs and buttons follow the theme instead of fixed blue.
- Text selection now scrolls when a handle is held at the top or bottom edge, so you can select more than one screen, and a link wrapped inside a split-screen pane copies as one piece.
- An updated container is now judged within a minute (healthy or unhealthy at once, 30 seconds of uptime when the image has no healthcheck), and paste uploads retry a brief server outage.
- Container update checks are much faster: each host is read with a couple of batched commands, and each image is looked up once, in parallel, instead of per container.
- Container update checks now show progress per host with the time elapsed, have a Cancel button while running, and stop a stuck host after 8 minutes instead of running on.
- Duplicate starter snippets (Listening ports, DNS lookup, Public IP and others) are merged into one.
- German, Spanish and French are now fully translated; about 3,550 strings in each were still English, and VM power messages no longer mix in English verbs.
- Every screen now fits the window: lists and forms are centered with a sensible width, long forms use two columns on tablets, and the compose and run editors show the editor next to its options.
- Password, username, search and port fields now use the right keyboard and autofill; delete and reset buttons are red; icon buttons show a tooltip.

- The three Monitoring threshold sliders (CPU, memory, disk) now show their value.
- Container Updates has an Update all button next to Check all now. It updates every listed container in turn, shows live output (host, the exact command selected—composemgr when installed, otherwise docker compose or docker-compose—steps, pull output, and a result per container) with a progress bar, updates a compose project once instead of once per container, and ends with how many updated and how many failed. An update that exits 0 is done and leaves the list straight away.
- Container Updates is now accurate. Updated containers no longer stay listed (a duplicate record or a check running at the same time could re-flag them), the notification and every count agree, and stopped containers are re-checked. When a host cannot be connected to, its container list cannot be read, a check errors, or the container no longer exists, its updates are removed and the page tells you how many and why instead of showing a stale list.
- "Last seen up", "Last checked" and the dashboard status dot now update from live metrics, a host a live session is reading no longer shows as Down, and the Multi-Host Dashboard no longer goes blank when one container call stalls. Host history, "Recently connected" and "Most used" now count SFTP, port forwards, split panes, Tasker and cluster commands. Cloud accounts show the right refresh time, and editing a VNC host or hypervisor no longer resets its connection count.
- Settings that did nothing now work: Security Lock with Lock Timeout (device biometric or screen lock after the app has been in the background), Biometric Authentication on the PIN screen, Max Tabs, Auto Reconnect, Strict Host Key Checking, the default port, timeout and compression for new connections, and the terminal bell vibration. Settings defaults now match what the screens show.
- Container updates and host status no longer come back after you clear them: pending updates, the last update check time, and a monitored host's up/down state and "Last seen up" are per device and no longer overwritten by sync. Debug logs sent through Report Issue now keep the most recent lines instead of the oldest, and Settings > Monitoring thresholds no longer show "%%".
- The debug log is on by default in devel builds and off by default in production builds, and you can turn it on or off at any time in Settings > Logging in any build. While it is on it records everything, including errors the app used to swallow silently, and it no longer drops lines at busy moments. A failed built-in Tor start shows tor's last output in the error and the log, and a stuck tor process no longer blocks the retry. Report Issue uploads keep warnings and errors from the part of the log it has to cut, and retry smaller if the paste service says the log is too large.
- Connecting through the built-in Tor now waits long enough for Tor to build a circuit (at least 60 seconds) and accepts hosts given as IP addresses.
- Transfers show a correct speed and ETA after a pause or resume, and Proxmox VM lists no longer wait on a slow guest agent.
- Pinch-to-zoom is gone. Change the terminal font size with the volume keys (Settings > Terminal > Volume Key Action) — the size you set is now saved and new terminals start at it. VNC and SPICE displays keep double-tap zoom.
- The version shown in Settings and About is now each build's own identity (release number, timestamped beta, or commit id for devel builds), and a later build always installs over an earlier one.
- A new System update snippet updates a server with whichever package manager it has (apt, dnf, yum, zypper, pacman, apk, xbps, pkg), using root or sudo as available. Duplicate snippets left by syncing starter sets between devices are merged.
- Container update settings work at three levels: global, per host, and per image or compose stack, with the most specific winning. A new Updates tab on Docker and Podman hosts shows available updates and lets you change each level. A host's own update settings (check, auto-apply, interval) are under the overflow menu > Update settings, and the Updates tab shows a one-line summary with Check now. Invalid intervals keep the settings dialog open, and simultaneous setting changes no longer overwrite each other.
- Compose containers update through compose as a whole project (using composemgr when installed) and standalone containers through recreate; the two are never mixed.
- A new Container Updates page (drawer, Insights, with a count badge) lists pending updates across hosts, each with an Update button, plus Check all now. Update alerts are now one notification for everything, and it opens that page.
- Domains in the Domain tracker now have a Linked host (automatic, a saved connection, or none), so many domains can point at one server and each offers a tap-to-connect row. The connection screen keeps its VPS link, now below Authentication, and a cloud instance you already have as a saved connection is listed once in the host pickers, with a Cloud badge. The Domain CSV export includes the link when you use it.
- A pane group that fails to open now shows why each host failed instead of "Connection not found", and a refused SSH key is reported as that, with what to do about it.
- Links that herdr, tmux, vim and similar split-screen apps wrap at their pane edge are now detected as one link and tappable from every row.
- Selecting text in vim, neovim, tmux, herdr and other split-pane apps now stays inside the pane you start in, for both the highlight and the copied text. Select All still takes the whole screen, and a Block button on the selection bar gives a plain rectangle.
- SSH connections now link to their tracked VPS and domain automatically (by IP address and domain name). The connection screen shows the match and lets you change it, the trackers list the connections with a tap-to-connect row, and renewal reminders say which servers are affected.
- Re-importing a domain list or VPS file now updates what you already track (domains by name, VPS hosts by IPv4 or IPv6) instead of adding duplicates, and keeps your reminders and notes.
- With a linked identity, SSH errors now name the identity's username (the one actually used), the connection's User field says which one wins, and an identity without a username no longer vanishes when saved.
- Proxmox login tickets are renewed silently, so long-open Proxmox screens no longer fail after 2 hours.
- Settings sliders (font size, line spacing, thresholds) no longer allow values below their minimum.
- Proxmox consoles now open with API-token profiles (graphical consoles only; Proxmox does not allow serial consoles for tokens).
- A Proxmox account whose only second factor is a passkey now gets a clear message (add TOTP or use an API token) instead of a generic login failure.
- With no container hosts the background update check does nothing: no error, no notification.
- Every compose stack action (start, stop, pull, restart) uses composemgr when the host has it, and stacks that are down stay in the Stacks list so you can edit them and bring them back up.
- Update checks now run in the background on their own schedule and can connect to saved hosts themselves.
- VPS and Domain trackers can renew, cancel, or delete several entries at once. Rows are easier to read, and past-due items can be marked renewed or canceled. Renewal reminders now fire for past-due items.
- Proxmox SPICE consoles connect again (the proxy the cluster returns was being dropped), and terminal escape strings such as the kitty graphics probe no longer print stray text.
- Selecting terminal text shows its Copy bar next to the selection, and double tap and link long-press work with mouse support on.
- Cluster command output shows everything for each host.
- Cleaner, more consistent screens, icons, and dialogs across the app.

## Wave 79 — Container host list refresh

- The Containers page reloads its host list when it becomes active, so saved hosts appear without navigating away and back.

## Wave 78 — Proxmox console selection

- Proxmox VM consoles prefer SPICE, then VNC, then serial, so a configured graphical display is selected ahead of a serial console.

## Wave 77 — Herdr multiplexer support

- Herdr can be selected for terminal multiplexer launch and PRE-key control. Named sessions and the default Ctrl+B prefix are supported.

## Wave 76 — route and host-list fixes

- Bundled Tor routes stay enabled on supported devices, and failed Tor checks show why startup failed.
- Ungrouped SSH hosts can be collapsed and expanded; the choice is remembered.

## Wave 75 — quick split controls

- Quick horizontal splits route IME, hardware-keyboard, and custom-keyboard input to the focused terminal.
- The split pane has visible focus and close controls, and split sessions respect a host's Mosh setting.

## Wave 74 — group management and device sync

- Group reordering follows the dragged row through the list and saves the final order.
- Group icons display as icons in group management.
- Create and select a group directly from the host editor.
- Database edits now start the configured debounced sync automatically.

## Wave 73 — audit, automation, and recording fixes

- Panes tabs close automatically after the final pane closes or all pane sessions end, including after Activity recreation.
- SSH jump hosts authenticate with the route's selected key, including encrypted keys and attached SSH certificates. Changing a connection or identity's auth mode keeps its saved password; clearing it removes the saved credential, and that choice survives screen rotation.
- Cast recordings use Documents/TabSSH on Android 10+, where Android permits non-media files. Videos remain in Movies/TabSSH.

- Startup credential migration preserves pending credentials and continues if secure storage initialization fails.

- X11 forwarding listens only on this device and closes disconnected relays promptly.
- Large file uploads no longer cause unrelated audit history to be deleted.
- Oversized Tasker/Locale requests are rejected without crashing or running a truncated command.
- Simultaneous recordings have separate filenames, and failed recording setup cleans up its resources.
- Recording sharing and deletion select finished files from the recording folder.
- Oversized server responses fail with an error instead of exhausting memory.

## Wave 72 — safer imports and recovery

- **Interrupted container updates restore the old service.** If an automatic
  recreate is cancelled or the transport fails after the old container stops,
  TabSSH now attempts rollback and restart before reporting the interruption.
- **Large or malformed imports are bounded.** Text, key, theme, tracker, SSH
  config, and bulk-import files are size-limited; QR pairing rejects malformed
  CBOR and invalid ports before showing profiles for import.
- **Tasker no longer leaks a connection at the tab limit.** A command that
  cannot get a tab closes the SSH connection it just opened, and cancelling a
  Tasker action now cancels the work instead of reporting an ordinary failure.
- **Saved terminal history and recordings stay within their size limits.**
  Session restore caps decompressed history, and transcript/asciicast limits
  count encoded bytes rather than character count.

## Wave 71 — Panes windows, and reconnect for every terminal protocol

### Panes

- **A pane window whose shell exited just hung there.** Type `exit`,
  reboot the host, or run `poweroff`, and the window kept showing the
  dead session as if it were live. Pane windows now notice, and the
  one that ended is greyed out with **Reconnect** and **Close window**
  over its last output — every other window in the group keeps
  running, untouched. That matters when sync is on and one command
  ends several sessions at once: you can bring back the ones you want
  and close the rest, instead of losing the whole group.
- **Tapping a pane made it active, but typing still went to the
  previous one** until you toggled the keyboard off and on. The
  keyboard now follows the pane you tapped, immediately.
- **Closing the last pane window left an empty tab** instead of
  leaving the terminal screen.
- **Reconnecting a pane window on a Mosh host silently reconnected
  over plain SSH.** It now comes back as Mosh, like the same host
  opened in a normal tab.
- **With sync input on, every pane window now shows the focus
  border**, since your typing goes to all of them — not just the one
  you tapped.
- **Host pickers stopped listing the same machine twice.** A container
  host linked to a saved SSH connection or Cloud instance no longer
  appears next to that host in Open new tab, the pane group editor,
  the port forward editor, or the Dashboard's Add hosts dialog.
- **The PIN screen blocks screenshots again.** Resuming any screen
  cleared screenshot blocking whenever the "Prevent screenshots" setting
  was off, which also undid it on the PIN screen and on the container
  log, config, and environment screens. Those screens now always block
  screenshots.
- **Credential dialogs could be screenshotted.** The identity password,
  registry credential, sync passphrase, and import/export password
  prompts now always block screenshots and screen recording, regardless
  of the "Prevent screenshots" setting.
- **The Infra tab's container list is now called "Containers"**
  instead of "Docker Hosts" — it covers Incus, Podman, and LXC/LXD too.

### Cloud Accounts

- **Hostinger VPS accounts can now be managed alongside your other cloud
  providers.** Add a Hostinger API token to import VPS hosts, check their
  live status and IP addresses, and start, stop, or restart them.


### VPS Hosting Tracker

- **The billing cycle is now three dropdowns instead of free text:**
  Every / Times per, a number from 1 to 9, and Month / Year. "Every
  1 Year" is Annually, "Every 3 Years" renews once every three years,
  and "6 Times per Year" renews every two months. Existing entries
  written as "annually", "anually", "yearly", "biennially" and so on
  are read as the matching cycle and shown the same way everywhere.
- **The renewal date must be a real date** — "May 15, 2027" or
  "2027, May 15" — or pick one from the calendar button. Anything else
  is flagged and not saved.
- **Enter N/A for a free VPS.** It is set to renew yearly on the next
  January 1st, so it still gets its reminder once a year.

### Telnet

- **A dropped Telnet session stayed dropped.** SSH sessions have
  always come back on their own after a network change or a silent
  drop; Telnet never did — it sat dead until you reconnected by hand.
  Telnet now reconnects the same way, backing off between attempts and
  waking the moment the network returns. A Telnet session that comes
  back is a genuinely new one (the protocol has nothing to resume), so
  you get a fresh screen rather than your old scrollback.
- **A post-connect command configured on a Telnet host never ran.** It
  does now, on connect and on reconnect, as it always has for SSH.

### Mosh

- **Mosh deliberately does not auto-reconnect**, and that is not an
  oversight. Mosh already survives roaming, sleep, and IP changes on
  its own — redialing on a network change would tear down a session
  that was never broken. If a Mosh session really is gone, reconnecting
  means starting a brand-new one on the far end, with none of the old
  session's state, so that stays your call: use Reconnect on the tab or
  the pane window.

### VNC and SPICE keyboard

- **The PRE key did nothing on VNC and SPICE tabs.** The first tap now
  asks whether the remote side runs tmux, zellij, or screen, and that
  choice is remembered for the tab; later taps send the prefix. Long-press
  the key to pick again.
- **CTRL, ALT, and SHIFT on the custom keyboard now reach VNC and SPICE
  sessions** when you type on a hardware keyboard or the on-screen
  keyboard. The key bar also no longer vanishes when a hardware keyboard
  is attached, and if you show it yourself it stays shown.

### Terminal menu

- **Six terminal actions were unreachable** and are back in the terminal
  bottom sheet: choose broadcast targets, split horizontally, save
  workspace, open workspace, record macro, and replay macro.
- **Recordings were only reachable from Settings.** The terminal menu now
  has a Recordings entry too, next to Record Video.

### Connections

- **A per-host font size or theme was saved but never used.** Set either
  on a connection's edit screen and it now actually applies to that
  connection's terminal tab — and to each pane individually inside a
  Panes tab — instead of every tab using only the global font size and
  theme.
- **Tapping a Telnet host in Hosts search opened the editor** instead of
  connecting, unlike tapping the same host on the Telnet sub-tab. It now
  connects on tap either way.

### One add button per screen

- **Screens showed two add buttons at once.** The SSH hosts sub-tab now
  has its own add button and Active has none; Docker hosts, hypervisors,
  cloud accounts, and groups hide the floating button while the empty
  screen already shows one, and the dashboard hides its overflow "Add
  hosts" item while an add button is on screen.

### Trackers

- **Domain and VPS tracker edits now sync right away** when sync-on-change
  is on, instead of waiting for the hourly sync or Sync Now.
- **A VPS renewal date no longer has the billing cycle glued to it.**
  Existing entries are cleaned up once, automatically.

### Consoles

- **A shared virt-viewer console file whose name ends in `.jnlp`** is now
  opened as the virt-viewer file it declares itself to be, not handed to
  the JNLP parser.

## Wave 70 — Session lifecycle fixes, console paste, tracker polish

### Tabs and panes now let go of their sessions properly

- **A pane that exited, rebooted, or dropped stayed "connected."**
  Pane windows were never registered with the tab manager, so the
  watcher that releases a host's SSH session when its last tab goes
  away never ran for them. The session stayed open, the active-session
  count stayed wrong, and re-opening the pane reattached to a dead
  shell. Each pane window is now watched the same way a normal tab is.
- **Closing one tab could kill another tab on the same host.** SSH
  connections are shared per host, and closing a tab or a split pane
  released the shared connection without checking whether anything
  else was still using it — so a second tab, or a pane in a Panes
  group, on the same host went down with it. Every release now checks
  every open tab *and* every pane window first.
- **Closing a Panes tab could freeze the app ("app isn't
  responding").** Tearing a session down does blocking network work
  (closing the SSH socket and the terminal's streams), and that was
  happening on the UI thread — on a dropped or half-closed connection
  it could sit there until the OS TCP timeout expired. Teardown now
  runs in the background; the tab disappears from the strip
  immediately as before.
- **A closed tab could come back as a dead tab after a restart.** The
  saved-session row for a tab was only cleaned up on the next
  save/pause cycle, so if the app was killed between closing a tab and
  that cycle, the tab was restored on the next cold start as a zombie.
  The row is now deleted as part of closing the tab.

### Consoles

- **Pasting into a VNC, SPICE, or RFB console dropped characters and
  felt stuttery.** Two causes, both fixed: the console sockets left
  Nagle's algorithm on, so small key events sat waiting to be
  coalesced (the SSH and Telnet transports already disabled it); and a
  paste was fired out as a tight, unpaced loop of key events that
  overran the far end. Pasted text now goes out at a steady rate, off
  the UI thread, in order, even if a second paste starts before the
  first finishes. Single keystrokes are unaffected.
- **A `.vv` or `.jnlp` console file can now be shared to TabSSH** from
  a file manager or browser to open it as a console session. Note that
  "download, then Open with TabSSH" still does not work — downloaded
  files are handed over with an opaque path that carries no file name
  or extension, so there is nothing to match on. Use Share instead.

### Trackers

- **Domain Tracker and VPS Hosting Tracker rows are now cards** with a
  leading color stripe tinted by how close the renewal is (overdue,
  under two weeks, under four weeks, fine, unknown), so urgency reads
  at a glance. The old alternating row shading and dividers are gone.
- **Both trackers gained Sort and Filter toolbar actions.** Sort by
  name, renewal/expiry date, or (VPS) price; filter to All, Overdue,
  Expiring soon, or Canceled. Both choices persist per tracker across
  restarts, and filtering everything out gets its own empty state.
- **Both trackers now sync across devices.** Domains and VPS hosts were
  the only saved data a backup kept but a sync left behind, so renewal
  dates, reminder settings and notes had to be re-entered per device.
  They now sync like everything else, each behind its own toggle in
  Sync Settings (both on). Deletions travel too — including the
  automatic 30-day sweep of canceled entries — so a deleted entry no
  longer comes back from another device.

### Fixed

- **Opening a stack from the container dashboard crashed the app.**
  The screen looked up its toolbar by the id of the bar that wraps it
  rather than the toolbar's own, and threw before it ever drew.

## Wave 69 — Panes, Stats moves to Insights, connection stats overhaul

### Panes: tiled multi-terminal tabs

- **Up to 6 SSH/Telnet/Mosh sessions in one tab, tiled in a resizable
  grid** — build a named group of hosts once, launch it as a single entry
  in the terminal tab strip, and click any pane to focus it. The custom
  keyboard bar (including the PRE key) always targets whichever pane is
  focused. Duplicate hosts and a per-window working directory are both
  supported, and each pane can be closed individually without tearing
  down the whole group. Below a narrow screen width the grid auto-stacks
  into a scrollable single column.
- **Closing a Panes tab asks Disconnect All or Keep Running in
  Background** — the latter detaches the tab from the strip but leaves
  the sessions alive, so relaunching the saved group reattaches instead
  of reconnecting from scratch.
- Saved pane groups back up and sync like any other saved item, with
  their own independent sync toggle.

### Terminal now behaves like a touchpad, not a mouse

- **Swipe/drag scrolling in the terminal is now 1:1** — dragging or
  swiping the main terminal area scrolls exactly as far as your finger
  travels, like a laptop touchpad, instead of the old fixed 3-lines-
  per-line-of-travel mouse-wheel gearing.
- **Fixed: the right-edge scrollbar had a dead touch target** on
  gesture-navigation devices — the OS back-gesture inset was eating
  touches near the screen edge before the app ever saw them. The
  scrollbar (and the new left-edge zone below) now explicitly exclude
  themselves from that system gesture area.
- **New: a left-edge "wheel zone"**, the same width as the right-edge
  scrollbar's touch strip — a mouse-wheel-notch equivalent. A quick
  flick scrolls exactly one notch; a sustained drag repeats one notch
  per line of travel for as long as you keep dragging. Notch size is
  configurable in Settings → Terminal ("Wheel zone lines per notch",
  1–10, default 3). The right edge stays a pure drag-to-scrub
  scrollbar (xfce4/konsole-style) and swipe left/right still changes
  tabs — the terminal surface is now three distinct touch zones plus
  the touchpad-style middle, matching how a real touchpad/trackpad+
  scrollbar setup behaves.

### Stats moved to the nav drawer, under Insights

- **The Stats tab is no longer a top-level tab** — it now lives in the
  nav drawer under a new "Insights" entry, freeing up space in the main
  tab bar.

### Connection stats overhaul

- **"Last connected" is now visible, not just for screen readers** — the
  existing "Connected N times" line under a host now also shows a
  relative time, e.g. "Connected 42 times • 2h ago".
- **The Frequent list now uses a real hybrid score** — count and recency
  are both weighted (an exponential recency decay on top of connection
  count) instead of a flat "most-used first" sort that gave zero weight
  to how recently a host was actually used.
- **Connection counts are now tracked per device and never overwritten
  by sync** — usage counters (host connection counts, macro/snippet
  usage counts, theme usage counts) are local stats about this device,
  not shared state, so syncing another device no longer resets or
  overwrites them.
- **VNC hosts, Cloud Account instances, Hypervisor VMs, and Container
  hosts now all track connection count and last-connected**, matching
  what SSH/Telnet/Mosh hosts already had — visible the same way, and
  also never synced.
- **Fixed: every SSH connect was incrementing the connection count
  twice** — a duplicate increment fired from both the session-established
  listener and the tab's own connect path.

### Per-host PRE-key bindings

- **Each host can now bind PRE to its own tmux/screen/zellij key,
  independently of the global default** — Settings still sets the
  app-wide default prefix for each multiplexer type, but a host's own
  edit screen can now override tmux, screen, and zellij separately, e.g.
  one host's tmux session binds PRE to `C-a` while every other host
  keeps the global `C-b`. Leaving a host's binding blank keeps using the
  global default for that type.

### Session video recorder

- **Record a tab to video** — "Record Video…" on any visible tab (SSH,
  VNC, Panes) captures the screen to mp4 via Android's screen-recording
  consent flow. On an SSH tab you can additionally record an asciinema
  `.cast` alongside it, so you get a real terminal-cast file (not just
  pixels) from the same "start recording" action.
- Videos save to `Movies/TabSSH`; on Android 10+ casts save to
  `Documents/TabSSH` because MediaStore restricts non-media files to Documents
  (older Android stores both in `Movies/TabSSH`). A Share action appears in
  the post-stop dialog once recording finishes.
- Recording pauses (not stops) if you swipe away from the recorded tab,
  and auto-stops with a toast if that tab is closed while recording.
- mp4 quality (Low/Medium/High) and whether the `.cast` is included by
  default are both configurable in Settings.

### Fixed

- **Multi-line paste dropped or split lines after the first** — pasting a
  multi-line file or snippet into an SSH terminal could submit only the
  first line, with the rest arriving as separate individual input instead
  of one paste. The bracketed-paste open marker, pasted body, and close
  marker were being sent as separate writes with no guaranteed ordering,
  so the remote could see a broken paste block and fall back to treating
  line breaks as Enter presses. Pastes of any size now always go out as
  a single write, so this can no longer happen regardless of paste
  length.
- **Pasting, the clipboard menu, and the custom keyboard bar didn't work
  on a standalone VNC tab** — they were gated on a check that only
  matched console (multiplexer) tabs, so a plain VNC tab always reported
  "No active session" for those actions.
- **The PRE key's visual state could bleed across terminal tabs** when
  swiping between them.
- **A rare intermittent character drop/reorder near the cursor** when
  recalling terminal history.
- **Several Panes-specific bugs**: rendering glitches, keyboard routing,
  split direction, duplicate-host handling, and per-window close all
  fixed after the initial release.
- **A ~2 second delay opening the Panes add-member picker.**
- **A Room migration crash on some upgrade paths**, plus the app now
  asks to re-enter credentials on an auth failure instead of failing
  silently.
- **The default remote path for container compose/run configs** changed
  to `/srv/$USER/{compose,docker}` for a cleaner, more predictable
  layout.

## Wave 68 — Auth tab restructured, Frequent gets its own menu

### Identities is now Auth

- **The "Identities" tab is renamed to "Auth" and moved to the end of the
  tab bar** (Frequent, Hosts, Stats, Infra, Auth), split into four proper
  sub-tabs — SSH, VMs, VNC, Keys — instead of one long scrolling screen.
  Every action you had (create/edit/delete, apply-to-connections, install
  key on server, cert attach, export, and so on) works exactly as before;
  only the layout changed.
- **The app remembers which sub-tab you were on** — for both Auth and
  Infra, switching away and back (or force-stopping and relaunching)
  returns you to the same sub-tab instead of resetting to the first one.
- **Deep links land on the right sub-tab** — "Configure OCI" now opens
  straight to Auth → VMs, and the unresolved-keys prompt / Ctrl+Shift+K "SSH
  Keys" now open straight to Auth → Keys, instead of just the Auth tab.

### Frequent gets a long-press menu

- **Long-pressing a card on the Frequent tab now opens a menu** — Connect,
  Browse Files (SFTP), and Edit — matching the quick actions already
  available on Hosts. Duplicate and Delete stay Hosts-only, since Frequent
  is a shortlist, not where you manage the connection record itself.

### Small cleanup

- **The redundant "Connections" toolbar label under Hosts is gone** — the
  tab label above already says "Hosts", so the toolbar no longer repeats
  it.

### Fixed

- **Pasting multi-line text into a VNC or SPICE console only sent the
  first line** — the rest of the paste silently turned into a single
  Enter keypress. Line breaks in a VNC/SPICE paste now press Enter
  correctly, just like they already did over SSH/Telnet.

## Wave 67 — Routing & Forwarding, built-in Tor

### Reusable network routes

- **Set up a proxy or jump host once, reuse it everywhere** — the
  old per-connection "Proxy / Jump Host" form is now a picker.
  Define a route (HTTP / SOCKS4 / SOCKS5 proxy, or an SSH jump
  host) once under the renamed **Routing & Forwarding** section,
  then pick it on any connection. No more re-typing the same
  bastion or proxy on every host.
- **Per-connection choice** — each connection can use a saved
  route, connect **Direct** (ignore everything), or **inherit the
  global default route** you set once for the whole app.
- **Your existing proxy/jump settings are migrated automatically**
  — every connection that already had inline proxy or jump-host
  config is turned into a saved route and linked, with nothing
  lost. No passwords move into the database: proxies authenticate
  by username, and jump hosts reuse the connection's own
  credentials, exactly as before.

### Tor, two ways

- **Orbot preset** — one tap fills in a SOCKS5 route pointing at
  Orbot's default `127.0.0.1:9050`, for routing SSH through Tor via
  the Orbot app.
- **Built-in Tor** — when a bundled `tor` binary is present for
  your device, a **Tor (built-in)** route runs Tor inside TabSSH
  as a loopback SOCKS proxy — no separate app required. SSH traffic
  is then routed through Tor just like any other SOCKS5 proxy.

### Unified section

- **Routes and port forwards, one place** — proxies, jump hosts,
  and port-forward rules now live together under **Routing &
  Forwarding**. Routes are included in backups and restore.

## Wave 66 — Docker management, Tasker plugin, console polish

### Docker hosts

- **Manage Docker like Portainer, right from your phone** — add any
  server you already SSH into as a Docker host (new section in the
  Hypervisors tab) and get a full management UI: containers with
  start/stop/restart/pause/kill/rename/remove, live-follow logs,
  live stats, images with per-layer pull progress, volumes,
  networks, and an engine dashboard with disk usage.
- **Custom endpoints** — a Docker host doesn't have to reference a
  saved SSH connection: give it its own address, port, username,
  and auth (password, SSH key, or saved identity) and it stays
  fully separate from your connection list, like hypervisors.
  Passwords live only in the Android Keystore. Naming is optional —
  it defaults to the connection name or the endpoint hostname.
- **Compose stacks, paste-first** — paste a complete `compose.yaml`,
  give it a name, and the app saves it to a folder on the server
  (location configurable per host, created automatically) and runs
  it. Up / down / pull / restart with per-service status, plus a
  built-in editor for the compose file and its `.env`.
- **Single containers via a form** — a `run.yml` editor mirrors
  `docker run` flags (image, ports, volumes, env, restart policy,
  …) with a raw-YAML toggle for power users.
- **Enter any container as a terminal tab** — one tap opens
  `docker exec` in a normal swipeable tab, shell auto-detected.
- **Watchtower-style update checks** — the app compares your
  running containers against the registry twice a day (each host
  can turn checks off or set its own interval, and at most two
  hosts are checked at a time) and flags
  stale ones with a notification and an in-app badge. Optional
  per-container auto-update recreates the container from the new
  image unattended — keeping its full configuration — and rolls
  back automatically if the new one fails to come up. Docker Hub
  and private registries supported; credentials live in the
  Android Keystore, never the database.
- **No special server setup** — the app talks to the Docker socket
  through your existing SSH connection; if the server's sshd
  doesn't allow socket forwarding it falls back to the docker CLI
  automatically, and tells you exactly what to enable if you want
  the faster path.
- **One-tap container actions** — container rows now show the
  actions you use most: a start/stop button that follows the
  container's state, Logs, and Terminal, plus an overflow menu.
  Logs and exec dropped from three taps to one, and nothing hides
  behind a long-press any more (it still works as a shortcut).
- **Smarter layout everywhere** — manager tabs are ordered by how
  often you use them (Containers first, Dashboard last), every
  action menu is a bottom sheet with icons and destructive actions
  set apart at the bottom, and a failed connection shows an inline
  message with a Retry button instead of a dead-end screen.

### Tasker / Locale plugin

- **TabSSH is now a real Tasker/Locale plugin** — build Tasker
  tasks that connect, disconnect, run commands, or send keys over
  your saved connections, configured through TabSSH's own picker
  instead of hand-typed intents.
- **Locked down by default** — the integration ships disabled;
  turn it on in Settings → Tasker. Plugin bundles must reference a
  connection by its internal ID (handed out only by the config
  screen), so other apps can't target your servers by guessing
  names.
- **Privacy: command-result broadcasts no longer include terminal
  output by default** — any app on the device could read those
  broadcasts, so they now carry only the command's status. A new
  "Include Command Output in Broadcasts" toggle in Tasker settings
  (default off) restores the old behaviour if your flows need the
  output.

### Terminal and console polish

- **VM snapshots on every hypervisor** — Proxmox, VMware, and
  libvirt/QEMU join XCP-ng: long-press a VM to create, list,
  revert, or delete snapshots.
- **"Ask" multiplexer mode now actually asks** — connections set
  to Ask show a session picker right after connect: attach to any
  existing tmux/screen/zellij session, create a named one, or keep
  a plain shell.
- **The bottom terminal row is never cut off any more** — changing
  font, typeface, or line spacing could clip the prompt or tmux
  status line; the grid now always fits, and the last row sits
  flush against the key bar (no more odd blank band above it).
- **VNC and console tabs now react when their session ends** — a
  VM shutting down closes the tab cleanly (like `exit` does), and
  an abrupt drop shows a "Connection closed" dialog with one-tap
  Reconnect for saved VNC hosts.
- **VNC/console tabs take keyboard input properly** — the keyboard
  toggle, the custom key bar (ESC, arrows, F-keys), and latched
  Ctrl/Alt/Shift all work inside graphical sessions now.
- **VNC and console tabs appear in Active Sessions** — the
  Connections tab's session strip now lists every live tab, not
  just SSH; tap a chip to jump straight to it.
- **A real desktop-style scrollbar** — the terminal now shows a
  persistent right-edge scrollbar (konsole-style) instead of a
  vanishing overlay thumb, and swipe-scrolling is geared like a
  desktop mouse wheel (3 lines per line of travel).

## Wave 65 — Tab swiping works again

- **Fixed tab swiping breaking after touching the middle of the
  terminal** — a single tap outside the swipe edge zone could kill
  swiping between tabs entirely until you left the terminal screen.
  Swiping now works reliably from anywhere along the full height of
  the edge strip you configured in Settings, every time.
- **The swipe-edge setting now also applies when "swipe between
  tabs" is off** — the quick-fling tab switch in single-terminal
  mode previously ignored your configured edge width; it now uses
  it, and "Anywhere on tab" lets you fling from anywhere.

## Wave 64 — VM consoles and VNC quick-connect now open as tabs

- **Proxmox, XCP-ng, and libvirt VM consoles now open as swipeable
  tabs** alongside your SSH sessions, instead of a separate
  full-screen console screen. Swipe between them just like SSH tabs.
- **The main screen's VNC quick-connect now opens as a tab too**,
  for the same reason.
- **VNC and console tabs now survive being backgrounded** — switching
  away and back no longer risks losing or reconnecting the session.

## Wave 63 — PRE key now looks disabled when it is

- **The PRE key now stays visibly greyed out when you turn off "Enable
  PRE Key"** — before, the key kept its normal look even after being
  disabled, which made it seem broken or stuck. Tapping it while
  disabled still does nothing (as before), and long-pressing it still
  opens the picker so you can turn it back on.

## Wave 62 — Easier tab-swipe zone, with feedback when it's missed

- **Swiping between tabs is now easier to trigger** — the strip along
  each screen edge that starts a tab swipe is wider by default, so you
  don't need to hit it exactly.
- **A swipe that starts too close to the middle of the screen now
  gives a quick buzz and edge glow** — instead of silently doing
  nothing, so it's clear the swipe was intentionally ignored (the
  middle of the screen is reserved for terminal gestures like
  scrolling, vim/tmux navigation, and text selection).

## Wave 61 — Swipe and multiplexer-detection fixes

- **Tab-switch swipes no longer leak arrow keys into the terminal** —
  swiping left/right to change tabs could, in rare cases, send stray
  Down-arrow presses to the remote session. Fixed.
- **More reliable tmux/screen/zellij auto-detection** — the PRE key
  now correctly detects which multiplexer is running in more cases,
  including tmux sessions with a custom socket location.
- **Long-press PRE to manually pick your multiplexer** — if
  auto-detection ever gets it wrong, long-press the PRE key to open
  the same picker shown on first connect and choose the right one.
- **Tapping a wrapped login link now opens the whole URL** — long
  links that wrap across two or three lines (like a CLI device-login
  URL) used to open a cut-off link when tapped on the first line.
  Fixed.
- **Creating or closing a tab no longer permanently breaks
  swipe-to-switch-tabs** — if you had text selected on the terminal
  when a tab was added or closed, swiping between tabs could stop
  working until you left and reopened the screen. Fixed.

## Wave 60 — Hardware keyboards, correct keys, mosh reliability

- **Full hardware-keyboard support (Bluetooth, USB, OTG)** — the
  terminal now handles physical keyboards properly. Numpad Enter
  submits the line (it used to do nothing), and Shift/Alt/Ctrl
  combined with the F1–F12 keys are sent through correctly, so
  vim and tmux see modified function keys from a real keyboard.
- **Alt sends the right escape for every key** — Alt combined
  with any printable character (not just letters and digits) now
  sends the standard terminal escape, so bash/readline shortcuts
  like Alt+. (insert last argument) and Alt+/ (complete), plus
  emacs and tmux Alt+punctuation bindings, work as expected on
  both the on-screen and hardware keyboards.
- **No more doubled characters when typing with predictive or
  CJK input** — glide typing, pinyin, and other predictive
  keyboards used to duplicate each character as the word was
  being composed. The terminal now waits for the input method
  to finalise the word before sending it, so what you type is
  what arrives.
- **Mosh no longer gives up on a working connection** — a short
  internal timer could abort a mosh session that was simply slow
  to draw its first screen (common on high-latency links),
  falling back to plain SSH for no reason. Mosh now falls back
  only on a genuine failure it actually reports — UDP blocked, a
  firewall in the way, or mosh-server not installed — and
  otherwise lets the session connect at its own pace.
- **Swipe up/down now scrolls full-screen programs and vim/less/
  man/htop** — swiping while an alt-screen program was running
  used to do nothing, because those programs have no client-side
  scrollback to scroll through. Swipes are now forwarded as
  Up/Down key presses instead, which these programs already
  understand as navigation. Multiplexers (tmux, zellij) already
  scroll their own history via swipe when the multiplexer's
  mouse mode is on (tmux: `set -g mouse on`; zellij has it on by
  default) — that part isn't new here, and GNU screen has no
  mouse-scroll support to hook into regardless of configuration.

## Wave 59 — Network resilience, VNC console, connection polish

- **Tabs recover on their own when the phone loses and regains
  network** — a dropped Wi-Fi or cellular connection used to
  leave every open tab stuck at a dead prompt. The app now
  watches for the network coming back and reopens the shell
  channel on the same SSH session automatically. Tabs running
  under tmux or screen re-attach to the live session; raw
  shells get a fresh prompt (the pre-drop scrollback is kept
  in the buffer).
- **A visible "Offline" banner appears on the Multi-Host
  Dashboard** — when the phone is offline, host reachability
  checks are paused. The dashboard now says so plainly at the
  top of the screen, so a wall of grey "unreachable" hosts is
  never mistaken for every server being down.
- **Long URLs that wrap across two terminal rows are now fully
  underlined and tappable** — before, only the first row of a
  wrapped URL showed the tap-me underline; the continuation
  row rendered as plain text even though tapping it did open
  the full URL. The renderer now scans wrap segments as one
  unit and underlines every continuation row.
- **The clipboard is no longer wiped when it did not come from
  TabSSH** — the auto-clear used to fire on any clipboard
  content while a session was in the background, so text you
  copied from another app could disappear. Auto-clear now
  runs only for clips that TabSSH itself wrote AND marked as
  sensitive (like a password copied via a secure-copy action);
  everything else is left alone.
- **The About dialog now shows the real version and the build
  commit** — devel, daily, and beta builds used to all display
  the same hardcoded "Version 1.0.0". The dialog now reads the
  version, build number, commit hash, and build type straight
  from the running binary, so you can tell at a glance which
  build you are on.

### VNC / graphical console

- **XCP-ng hosts get a graphical VNC console** — pick an
  XCP-ng / XenServer host, choose a running VM, and the built-in
  VNC viewer opens against the hypervisor's console proxy. No
  extra client needed.
- **Direct VNC-over-WebSocket (websockify / noVNC)** — profiles
  can now connect straight to a `wss://` VNC endpoint without a
  side-channel proxy, so noVNC deployments and Kubernetes
  ingress paths just work.
- **QEMU consoles no longer break when the phone rotates** —
  the client used to send a "resize the remote desktop"
  request on every rotation, which QEMU rejects, producing a
  black screen. The resize request is now suppressed for
  servers that do not support it.
- **Snappier VNC updates** — when the server supports it,
  ContinuousUpdates is enabled automatically so the display
  streams changes instead of round-tripping a request per
  frame. The VM's own desktop name is also shown in the tab
  title.

### Multiplexer / mosh / connect speed

- **tmux and screen are detected and offered on first connect**
  — the app now probes the server at login time for tmux/screen
  and asks whether you want to attach or start a new session,
  instead of dumping you at a raw prompt.
- **mosh sessions fail fast and fall back to SSH when UDP is
  blocked** — the old behaviour was to hang for a full minute
  on hotel or corporate Wi-Fi that blocks mosh's UDP port.
  A short watchdog now cuts the wait and rolls the connection
  to plain SSH automatically.
- **mosh-client no longer crashes on Android with a "locale
  not set" error** — a missing UTF-8 locale on the Android
  runtime is now set up before mosh-client launches.
- **SSH connects noticeably faster** — the client pins a small
  set of fast key-exchange and host-key algorithms first, and
  each connect phase is timed so slow steps are visible in the
  Application Logs.
- **Connection failures now tell you what actually went wrong**
  — DNS failure, wrong port, refused connection, auth failure,
  and host-key mismatch each get their own message instead of
  the generic "socket error" that hid the real cause.

### Connection editor

- **Editing a connection is much more forgiving** — dozens of
  small bugs and layout issues in the connection editor are
  fixed: fields that reset while you were typing, spinners
  that flashed the wrong option, race conditions that dropped
  edits, accessibility labels missing on the auth pickers, and
  the "No Identity" option that used to hide the password
  field even though you needed it.
- **VNC profiles can now override the host password** — set
  a per-VM password without having to touch the parent host
  entry.
- **Shift (SFT) key added to the extra keyboard bar** — pair
  it with any other key for capitals, symbols, or shortcuts
  the on-screen keyboard cannot easily produce.
- **Monitor dashboard alert thresholds respect your global
  defaults** — new hosts used to inherit a 0% threshold,
  meaning every metric alerted immediately. New hosts now
  inherit the values you configured in Settings.

## Wave 58 — Editor / log viewer / PIN lock audit

- **Remote file editor no longer double-saves the same file** —
  tapping the Save action twice in quick succession used to fire
  two concurrent uploads against the same path, with whichever
  finished last silently clobbering the other. The Save menu
  item now disables itself while an upload is in flight, and a
  second tap shows "Save already in progress…" instead of
  racing.
- **Application Logs and Audit Logs no longer freeze the UI on
  large logs** — opening the Application Logs viewer used to read
  the entire `tabssh.log` file on the UI thread, which on slow
  storage could stutter or trigger an Application Not Responding
  warning. Both the log read and the export-to-file write now run
  in the background and stream the file line-by-line.
- **Exported Audit Log CSV files are now correctly quoted** —
  the CSV exporter wrote unquoted fields, so any command or
  output containing a comma, a newline, or a double-quote
  produced a corrupt file that no spreadsheet could open
  cleanly. Every field is now wrapped in quotes and internal
  quotes are doubled as the CSV standard requires.
- **PIN lock brute-force budget now survives force-stop** — the
  failed-attempt counter used to live in memory, so anyone who
  burned four wrong guesses could simply kill the app to reset
  the budget. The count is now saved to disk and restored when
  the lock screen reopens, and a successful unlock or a fresh
  PIN setup clears it.
- **Deleting a session transcript no longer briefly freezes the
  list** — transcript delete used to walk the filesystem on the
  UI thread; it now runs in the background and reports success
  or failure when it finishes.

## Wave 57 — Activities deep-dive audit

- **Keyboard Layout Editor now has a "Reset to default"
  action** — open the editor, tap the overflow menu in the
  top bar, choose "Reset to default", and the layout snaps
  back to the factory rows. The change is shown in the
  preview immediately but is not saved until you tap the
  Save button (the floppy-disk icon at the bottom-right) —
  same as every other change in this screen, so an
  accidental tap will not overwrite your real layout.

## Wave 56 — SFTP activity audit

- **"Select All Local" and "Select All Remote" now actually
  work** — the two SFTP menu items were stubs that did nothing
  when tapped. They now select every file in the current pane
  (folders are skipped) and confirm with a toast like "Selected
  12 local file(s)" so you can immediately upload or download
  the whole listing.
- **Tapping Upload / Download before the SFTP session has
  finished connecting no longer crashes the app** — instead you
  get a clean "SFTP not connected yet" message and the activity
  stays open.
- **Two SFTP menu entries that did nothing were removed** —
  "Transfer Settings" and "Bookmarks" were placeholders that
  led nowhere. They are no longer in the menu so the only
  options shown are ones that work.

## Wave 55 — Edit-activity deep-dive audit

- **Editing a connection no longer silently forgets its
  identity** — opening an SSH connection that was bound to a
  reusable identity used to reset the identity dropdown to
  "No Identity" because the form was restored while the identity
  list was still loading in the background. The editor now waits
  for the identity list to finish loading before restoring the
  selection, so identity-bound profiles open with the right
  identity already selected.
- **Connection editor asks before discarding your edits** — the
  Back button and the Cancel button now prompt "Discard changes?
  — Discard / Keep editing" when you have unsaved edits. A clean
  form (no edits made, or saved successfully) closes immediately
  without nagging.
- **Editing a VNC host no longer kicks it out of its group** — the
  VNC host editor was rewriting `groupId = null` and overwriting
  the original creation time on every save. Group membership and
  creation time are now preserved across edits; only the fields
  you actually change get updated.

## Wave 54 — Fragments deep-dive audit

- **Performance screen no longer paints the 1-minute load colour
  twice per metrics tick** — a duplicated block was running the
  same green/orange/red color decision back-to-back. Removed the
  dead duplicate. No visible change other than slightly less work
  per refresh.
- **Hypervisor delete and "Refresh Status" tied to the visible
  screen** — both were running in the older Fragment-wide scope, so
  a slow delete or a slow status probe could still try to show a
  Toast against a screen you had already navigated away from.
  Both are now scoped to the visible view and capture the screen
  context up-front, so navigating away mid-operation is safe.
- **Bulk-edit identity dropdown no longer resets while you are
  using it** — the identity picker in the bulk-edit dialog was
  being rebuilt every time the identity table emitted a change
  (which could happen mid-edit if a background sync ran). It is
  now populated exactly once when the dialog opens.

## Wave 53 — Keyboard & tabs deep-dive audit

- **Friendlier tab-limit message** — opening a new SSH tab when you
  have already hit your max-tabs setting no longer flashes a generic
  "Failed to create terminal tab" before closing the screen. You now
  see "Tab limit reached (N tabs open). Close a tab before opening a
  new one." and the freshly-opened SSH connection is torn down
  cleanly so it does not linger in the background.
- **FN mode is robust against layout changes** — if the keyboard
  layout is updated while you have the FN row showing, the FN-swap
  snapshot is now cleared so the next FN toggle paints the new layout
  rather than the stale one.
- **Legacy `CustomKeyboardView` removed** — the multi-row keyboard
  view has been the only one wired up for several releases; the
  unused single-row sibling and its layout XML are gone. No visible
  change.
- **`KeyboardLayoutManager` slimmed down** — the unused single-row
  CSV save/load methods were removed; only the multi-row JSON
  helpers everything actually uses remain. No visible change.
- No regressions to keyboard input — all key sequences (arrows, F1-F12,
  HOME/END/PGUP/PGDN, FN swap) and DECCKM application-cursor mode
  continue to send the correct ESC-prefixed sequences.

## Wave 52 — Subsystems audit: orphan code removal

- **Removed the orphan `accessibility/` package** — `AccessibilityManager`,
  `HighContrastHelper`, `TalkBackHelper`, and `KeyboardNavigationHelper`
  were never invoked from any Activity, Fragment, or View. The real
  accessibility surface in TabSSH is the contentDescription / Material 3
  default screen-reader path through the layouts.
- **Removed orphan `ProxyManager`** — proxy support is genuinely wired
  through `SSHConnection.setupHttpSocksProxy()` driven by per-host
  profile fields; this parallel implementation had no callers.
- **Removed orphan `MultiplexerManager`** — tmux / screen / zellij
  auto-launch is the path through `SSHTab.buildMultiplexerCommand()` and
  the gesture mapper; this older sibling was unused.
- **Removed orphan `KeyboardHandler`, `PlatformManager`, and
  `ValidationHelper`** — zero callers anywhere in the app.
- **Dead theme parsers removed** — the iTerm scheme parser was a stub
  that always returned null; the VSCode and TerminalSexy parsers were
  unreachable. Only the JSON theme path remains, which is the one
  `ThemeManager` actually uses.
- No behaviour change visible to users — every removed file was
  unreferenced; `make check` still passes cleanly.

## Wave 51 — SFTP + Backup audit fixes

- **SFTP resume downloads no longer corrupt the file** — resuming a
  partially-downloaded file previously truncated the already-downloaded
  prefix to zero bytes and wrote only the tail of the stream after the
  resume offset, silently producing a corrupt file that looked like a
  successful "recovery". The resume path now appends after the existing
  bytes, matching how `ChannelSftp.RESUME` is supposed to work.
- **Encrypted backups are now detected as encrypted** — `isBackupEncrypted`
  used a base64 regex that never matched the raw AES-GCM binary actually
  produced by the v3 backup writer, so the UI skipped the passphrase
  prompt and then failed with a confusing JSON parser error. The check now
  reads the `TABSSH_SYNC_V2` magic header directly.
- **Backup validator no longer reports valid sections as invalid** — each
  per-section sub-result (connections / keys / preferences / themes) hard-
  coded its `isValid` flag to `false`, so any future code consuming the
  per-section flag would treat clean backups as broken.

## Wave 50 — Settings audit cleanup

- **"Show connection notifications" and "Vibrate" toggles work again** — both
  switches in Settings → General → Notifications were saved but no
  notification code path consulted them. The global vibrate switch now
  suppresses haptics across every per-profile alert mode, and connection
  notifications are gated by the matching toggle.
- **Duplicate SSH Agent Forwarding switch removed** — the same setting
  appeared in both Settings → Connection and Settings → Security. Removed
  the duplicate from Security; Connection is the canonical home.
- **Settings numeric inputs no longer crash on bad input** — Connection
  Timeout previously threw an exception on an empty or non-numeric entry;
  Keepalive, Max Tabs, Tasker Command Timeout, Audit Log Size, and Audit
  Retention had no bounds at all. All six now reject invalid input with a
  clear message and enforce sane minimum/maximum bounds.

## Wave 49 — SSH bytes-transferred counter actually counts

The per-connection `bytesTransferred` figure shown in connection stats and
session snapshots was always `0 B` regardless of how much traffic flowed
through the session. The counter is now wired into the shell stream
accessors and increments on every read/write — connection dashboards and
session persistence finally show real numbers.

## Wave 48 — Settings that were silently broken now work

Four settings that previously appeared to do nothing have been wired up to
their actual feature paths:

- **Confirm on exit** — Settings → General → "Confirm on exit" now actually
  shows an "Exit TabSSH?" prompt when you press Back
- **SSH Agent Forwarding (default)** — the Security setting now controls the
  default for new connections; previously the toggle saved but the SSH
  connection layer read a different key, so the switch had no effect
- **Debug Log Level** — the verbosity dropdown in Settings → Logging now
  filters log output in real time; Verbose / Debug / Info / Warning / Error
- **Max host log size** — the per-host log SeekBar in Settings → Logging now
  governs the rotation cap (1–10 MB); previously host logs kept the same
  hard-coded 1 MB cap regardless of the slider position

## Wave 47 — Reliability fixes

- **Tapping wrapped URLs now works** — links that span multiple terminal rows open correctly instead of being cut off
- **Tab switching no longer freezes the terminal** — switching tabs then back no longer left the terminal unresponsive
- **Swipe lock during text selection** — horizontal swipes can no longer accidentally switch tabs while selecting text
- **Removed SEL key** — text selection is now entered via "Select Text…" in the clipboard menu (📋)
- **`Ctrl+` shortcut notation** — the `+` separator is now accepted alongside `Ctrl-`, `C-`, and `^` in custom key bindings

## Wave 46 — Your data is safe across updates

Connections, SSH keys, themes, snippets, and all other saved data now survive
app updates. A long-standing bug caused the app to wipe and recreate its
database whenever it detected a version mismatch — instead of migrating your
data forward. That bug is fixed; going forward updates will never erase your
configuration.

Several lower-level data safety improvements also landed in this wave:

- **WAL journal mode** — the database now uses SQLite's Write-Ahead Logging;
  writes are atomic even if the device loses power mid-write, eliminating the
  class of corruption that the old journal mode could produce
- **SSH key delete is now atomic** — the deletion order was reversed so a
  crash or power-off during delete leaves the key fully intact rather than
  partially deleted; credentials are flushed synchronously to disk before the
  database record is removed

## Wave 45 — Paste into vim actually works

Pasting text into the terminal now behaves correctly in vim, nano, and any
other editor. Previously, pasting a multi-line block could trigger
auto-indent, run commands, or corrupt the text. That's fixed.

- **Bracketed paste** — when vim (or any program) tells the terminal it
  wants paste mode, the app now wraps your clipboard content in the correct
  markers so the editor receives it as a plain insert, not a stream of
  individual keystrokes
- **Large paste support** — configs, scripts, SQL dumps, and other big
  blocks of text are sent in chunks so the connection stays responsive while
  pasting; line endings are automatically normalised

## Wave 44 — Hyperlinks light up and open with a tap

URLs and hyperlinks in the terminal are now visually underlined in blue, and
links produced by OSC 8-aware tools (such as modern versions of `ls`, `git`,
and `grep`) open the correct URL when you long-press the anchor text — no more
guessing from the surrounding characters.

- **Underlined links** — every URL (detected by pattern or embedded as an OSC 8
  hyperlink) gets a thin blue underline as it renders, so links are visible at a
  glance without having to tap first
- **OSC 8 support** — programs that emit `\e]8;;url\e\\anchor\e]8;;\e\\`
  sequences now have their URLs recognised and opened exactly; this covers
  `ls --hyperlink`, `git log` with hyperlinks enabled, `man`, `delta`, and
  anything else that follows the OSC 8 spec
- **Accurate long-press** — when you long-press an OSC 8 anchor the embedded URL
  is returned directly; regex detection is only used as a fallback when no OSC 8
  URL is present

---

## Wave 43 — URL detection improvements

Long-pressing a URL in the terminal is now more accurate:

- **More schemes** — `ftp://`, `ssh://`, `git://`, `svn://`, and `file://` are
  now recognised alongside the existing `http://` and `https://`
- **No more trailing punctuation** — a URL at the end of a sentence like
  `https://example.com.` no longer includes the period in the copied link
- **Word-wrapped URLs** — a URL that splits across two display rows is only
  joined when the row actually word-wrapped; the fix prevents an unrelated
  line from being accidentally glued onto the URL

---

## Wave 42 — Copy text now handles word-wrapped lines correctly

When you copy the screen content from a terminal session, long lines that
wrapped visually at the edge of the screen are now joined back into a single
logical line instead of being split at the column boundary. This affects both
SSH sessions and VM console sessions (Proxmox serial / Libvirt console).

---

## Wave 41 — VM power actions now always work

The Stop button used to silently do nothing on Proxmox, OCI, and Libvirt / KVM
hosts when the virtual machine's guest agent was absent or unresponsive. All
three have been switched to hard power-off, which cuts power immediately and
never gets stuck waiting for the guest OS:

- **Proxmox** — Stop now uses the hard stop API instead of the graceful ACPI
  shutdown that requires the QEMU guest agent to be installed
- **OCI** — Stop now uses the hard `STOP` action instead of `SOFTSTOP`; a
  secondary fix corrects a TLS pin storage bug that caused every Stop/Start/
  Restart action to show a certificate confirmation dialog (which timed out
  and rejected the request if not answered within 30 s)
- **Libvirt / KVM** — Stop now calls `virsh destroy` (immediate power-off)
  instead of `virsh shutdown` (graceful, guest-agent-dependent)

---

## Wave 40 — Identities tab clean-up

The Identities screen has been reorganised and polished:

- **New order** — Host Identities → SSH Keys → VM Credentials → VNC Identities;
  the most-used sections are now at the top
- **VM Credentials** — the former "Virtualization Identities" section is renamed
  and trimmed to Proxmox / VMware / XCP-ng only; OCI API-key credentials live
  exclusively in the OCI wizard now
- **VNC identity dialog** — the add/edit form now uses the same Material text
  fields as the rest of the app, with a proper password visibility toggle

---

## Wave 39 — Stability fix: database crash on first launch after update

Fixes a crash on startup ("Room cannot verify the data integrity") that
affected devices which had installed an intermediate build. The internal
database version has been bumped to force a clean rebuild of all tables.
**Note: all saved connections and identities will be wiped on this update.**
Back up your connections via Settings → Export before updating if you haven't
already.

---

## Wave 38 — Connection editor and bulk-edit polish

Several UX fixes across the Connections screen:

- **Identity picker works again** — tapping an identity in Connections → Edit
  host → Identity now correctly shows the selected name in the field.
- **Bulk edit all hosts in a group** — long-press any group header and choose
  "Bulk edit all hosts in this group" to open the full bulk-edit sheet
  pre-filled for that group.
- **Create Paste sheet fits your screen** — the debug-log / paste upload form
  now opens fully expanded and scrolls on small phones instead of being
  clipped off the bottom.

---

## Wave 37 — Mosh auto mode

Mosh now has three modes: **Off**, **Auto** (the new default), and **On**.

In **Auto** mode TabSSH silently tries to start `mosh-server` when you
connect. If it's installed you get Mosh — roaming, UDP, the works. If
it's not installed you get a normal SSH session with no error and no
fuss. You only need to set it to **Off** if you never want Mosh, or
**On** if you want a warning when Mosh isn't available.

This also fixes a long-standing issue where Mosh connections missed the
login banner (`Last login:`, MOTD). The old code briefly opened an SSH
shell to show that output, then wiped it when mosh-client took over.
The new code skips the SSH shell entirely and lets `mosh-server`'s own
login shell print the banner — which is what you actually see.

---

## Wave 36 — Export private key

You can now export any of your SSH private keys directly from the app.
Long-press a key → "⬇️ Export private key…", optionally enter a
passphrase, and save the file wherever you like. The exported file is in
standard OpenSSH PEM format — compatible with `ssh`, `ssh-keygen`, and
any other SSH client. Without a passphrase the key is unencrypted;
with one it's protected using AES-256-CBC.

---

## Wave 35 — Install SSH key on server

You can now push your public key to a server directly from the app — no
more manual copying and pasting. Long-press any SSH key → "⬆️ Install on
server…", pick one of your saved connections, and the app connects and
adds your key to `~/.ssh/authorized_keys` automatically. If the key is
already there it skips the duplicate. The `~/.ssh` directory and
permissions are created correctly if they don't exist yet.

---

## Wave 34 — SSH key import fixed

Importing an Ed25519 private key no longer shows garbled binary as the
key name. The parser was reading the wrong bytes as the comment field —
the same bug also meant the stored private key was unusable for auth.
Both are now fixed. Keys already in your library display correctly too.

---

## Wave 33 — Sessions survive backgrounding

TabSSH now saves your open terminal sessions automatically. When you
switch to another app or lock your screen, the current scrollback and
tab state are saved. If you come back within 24 hours, your tabs are
restored exactly where you left them — no reconnecting needed.

Security policies also run on background: auto-lock triggers if you
have it enabled, and the clipboard clears on schedule if you have
auto-clear configured.

---

## Wave 32 — Audit logging + connection groups

**Audit log** — When you enable audit logging in Settings → Logging →
Audit, the app now actually records what you'd expect: session connect
and disconnect, authentication results, SFTP file operations, and port
forward open/close events. The audit viewer was already there — the
recording was just never wired in.

**Connection groups** — Connections assigned to a group now appear
grouped in the Connections tab list instead of rendering as a flat list.

---

## Wave 31 — File handle and socket leak fixes

More under-the-hood reliability improvements:

- **SSH key import** no longer leaks a file descriptor per import — the
  stream was not being properly closed after reading
- **Telnet connect** no longer leaks a socket file descriptor on
  connection failures (timeout, refused, unreachable)
- **Session recording** start and stop are now leak-proof — a storage
  failure during recording init or shutdown can no longer leave a file
  handle open until the app exits

---

## Wave 30 — Deep reliability fixes (port forwards, tab cleanup, VNC)

A second round of under-the-hood fixes targeting resource leaks and crashes
that were only observable in edge cases:

- **Port forwards** are now properly torn down when you disconnect — a race
  meant the cleanup coroutine was cancelled before it ran, leaving tunnels
  "open" in JSch until the session fully dropped
- **Tab close** now fully cleans up background jobs and the terminal bridge —
  previously only the SSH session was torn down, leaving a memory leak per
  closed tab
- **VNC connect failure** no longer leaks a file descriptor — the socket is
  now always closed if the connection attempt fails
- **Keyboard shortcuts** (`Ctrl+Tab` / `Ctrl+Shift+Tab`) no longer crash if
  all tabs have been closed

---

## Wave 29 — Long press restored to terminal menu

Long pressing the terminal now opens the action menu again (copy/paste,
send text, font size, etc.) as originally designed. A regression introduced
when rewiring URL detection had quietly swapped it for a text-selection
overlay instead. Text selection is still available via the **SEL** key in
the keyboard bar.

---

## Wave 28 — Reliability: SSH session leaks, metrics, sync race

Under-the-hood fixes that improve stability, especially when running cluster
commands or viewing live performance metrics:

- **Cluster commands** now always clean up their SSH connection and background
  job — previously a connect failure could leave a "ghost" session open in the
  background
- **Performance monitor** SSH connection no longer leaks per reconnect attempt
- **Sync** — a rare race condition that could crash the sync logger on
  multi-core devices is resolved
- **Metrics collection** — fixed a crash reading network stats on devices with
  non-standard `/proc/net/dev` formatting

---

## Wave 27 — Bug batch: key export, proxy, IPv6, scroll render

- **SSH key export on older devices** — Ed25519 keys now export correctly on
  devices that fall back to ECDSA P-256 (API < 33 without full BouncyCastle
  JCE support)
- **Proxy bypass hosts** now survive a backup/restore or sync round-trip without
  splitting into extra entries
- **Port forwarding** with IPv6 bind addresses (`[::1]:port`) now works for
  DynamicForward, LocalForward, and RemoteForward
- **Terminal rendering** — fixed a column-position glitch for characters that
  follow a wide (CJK/emoji) glyph in the same row

---

## Wave 26 — Long press = menu, smooth scrolling

### Long press
- Long press on a **URL** → Open / Copy URL dialog (unchanged)
- Long press on **anything else** → terminal action menu

Copy and paste live on the dedicated clipboard key (📋) in the keyboard
bar — long press no longer starts text selection.

### Smooth scrolling (issue #8)
Terminal scrolling is significantly faster and smoother:

- The render loop previously called `drawText` **once per character** — up
  to ~2 000 GPU draw calls per frame on a standard terminal. Characters with
  the same colour and style are now batched into a single draw call per run,
  reducing GPU calls by up to 20×.
- Scroll invalidation changed from `postInvalidateOnAnimation` (next vsync)
  to `invalidate` (immediate), giving true 1:1 finger-to-content tracking
  instead of a one-frame lag.

---

## Wave 25 — Volume buttons can now scroll the terminal

A new **Volume Key Action** option in Settings → Terminal lets you choose what
the volume buttons do while a terminal session is focused:

- **Font size** (default — same as before)
- **Scroll** — Volume Up pages toward older history, Volume Down returns to
  the latest output
- **System volume** (off — pass the keys to Android)

---

## Wave 24 — Public key export fixed, scroll and spacing settings work

### Public key export (issue #7)
Generated SSH keys (Ed25519, RSA, DSA, ECDSA) now export in the correct
**OpenSSH `authorized_keys` wire format**. Previously all key types were
exported in X.509 SPKI/DER encoding, which `sshd` silently rejects — meaning
public-key authentication could never work with any key generated in TabSSH.
If you've been using public-key auth, please re-export your keys and update
your `~/.ssh/authorized_keys`.

### Vertical spacing setting now works (issue #9)
The **Vertical spacing** slider in Settings → Terminal now takes effect
immediately on all open tabs and persists across tab switches.

### Reverse scroll direction setting now works (issue #8)
Toggling **Reverse scroll direction** in Settings now takes effect as soon as
you return to the terminal — no more needing to restart the app.

---

## Wave 23 — Import/Export crash and password revoke fixed

- **Import/Export** no longer crashes if you tap a card in the first
  fraction of a second after opening the screen; a friendly "not ready"
  message is shown instead
- **Unsaving a password now actually removes it** — unchecking "Save
  Password" on an existing connection now clears the stored credential from
  the Keystore; previously the old password was silently reused even after
  you unchecked the option

---

## Wave 22 — Nine more bugs fixed

- **Cluster broadcast** dialog now shows which sessions you're broadcasting to
  (the session count was hidden by a dialog-builder conflict)
- **Pinch-to-zoom** no longer accidentally starts a text selection when the
  Select key was armed
- **Screen session list** now shows the correct attached/detached status and
  preserves session names that contain dots (e.g. `dev.backend.api`)
- **Split-pane** SSH session is fully released when the split is closed or the
  activity is destroyed — previously the SSH slot leaked and the notification
  persisted
- **Scroll fling** after `clear` no longer leaves a blank strip at the bottom
- **Sync monitoring cooldown** now applies correctly on the receiving device
- Two internal preference alias inconsistencies unified

---

## Wave 21 — Terminal menu tab switch fixed

Tapping a tab in the long-press menu after another tab had closed would
activate the wrong session. The row tap now looks up the live tab by ID
rather than using the position from when the sheet opened.

---

## Wave 20 — Sync and backup now cover everything

Five preference categories that were silently missing from both sync and
backup/restore are now fully covered:

- **Connection defaults** — default username, port, timeout, auto-reconnect,
  compression
- **Sync settings** — frequency, Wi-Fi only, per-category sync toggles
- **Multiplexer bindings** — gesture enable/type, per-type prefix keys (tmux,
  screen, zellij)
- **Accessibility** — high-contrast terminal, large touch targets
- **Proxy** — type, host, port, credentials, bypass list

Restore a backup or sync to a new device and every setting comes with it.

---

## Wave 19 — Bug batch: auth dialog, search, connect, ANR

Nine correctness bugs fixed in one batch:

- **Password prompt** now shows the "Password required for user@host" message
  above the input field — it was silently dropped by a dialog-builder conflict
- **Find in Scrollback** no longer shows "No active session" when invoked from
  the terminal menu — the controller now initialises lazily on first use
- **Clean-exit tab close** no longer triggers a double-`finish()` race that
  could cause duplicate navigation or toast spam
- **Connect timing** replaced a fragile 200 ms sleep with a proper main-looper
  yield; first bytes from the server are no longer dropped on loaded devices
- **Blank screen after connect failure** — the activity now closes itself when
  tab creation fails instead of leaving a useless empty screen
- **Disconnect no longer risks ANR** — JSch socket teardown moved off the main
  thread to a background IO coroutine
- **Long-press while scrolled** now detects URLs and shows the context menu for
  the correct line (scroll offset was computed differently from the render path)
- **Multiplexer probe** skipped when the profile has multiplexers disabled
- **tmux sessions named `foo:bar`** now parse correctly (separator changed from
  `:` to `|` in the tmux format string)

---

## Wave 18 — Scrollback fixed

Scrolling into terminal history no longer blanks the screen. A one-line arithmetic
error caused the canvas to be shifted by the full scroll offset instead of just
the sub-row fractional pixel remainder, making all content disappear the instant
you scrolled. Fixed.

---

## Wave 17 — Redesigned terminal menu

The long-press bottom sheet has been fully redesigned with Material Design 3
polish:

- **Drag handle** at the top — swipe down anywhere to close
- **"New Tab…"** is now a prominent outlined button — one tap opens a new
  connection without hunting through the menu
- **Tab list** shows every open session with a colour-coded connection dot
  (green = connected, amber = connecting, red = error, grey = disconnected);
  the active tab is shown in bold with a green check on the right; tapping any
  row switches to it immediately
- **Terminal section** — Toggle System Keyboard, Toggle Key Bar (label shows
  current state), Find in Scrollback, Select Text, Copy Screen, Snippets
- **Session section** — Broadcast to All Tabs, Port Forwarding, Share Session,
  Close Current Tab, Disconnect All
- **Settings** at the bottom, always one tap away
- Paste removed from this menu — it lives on the key bar where it's faster
  to reach

---

## Wave 16 — Terminal menu, settings cleanup

### Terminal long-press menu
The long-press menu now has everything you need without opening the command
palette. New items:
- **Toggle System Keyboard** — show or hide the on-screen keyboard
- **Toggle Key Bar** — show or hide the custom function-key bar (label
  updates to reflect current state)
- **Find in Scrollback…** — search the current tab's history
- **Paste** — paste clipboard contents into the terminal

### Settings cleanup
- Mosh command is now configured per-connection only (in the connection editor);
  the leftover "Global Mosh Server Command (legacy)" field in Settings →
  Connection is removed

---

## Wave 15 — PRE key shows your prefix, settings tidied

### PRE key label
The **PRE** key in the keyboard bar now displays the prefix shorthand you've
configured rather than always showing `PRE`. If you use tmux with the default
`C-b` prefix the key reads **^B**; change it to `C-Space` and you'll see
**^Sp**; set a custom `M-b` and it shows **M-b**. Reverts to `PRE` when no
multiplexer is active.

### Prefix field examples
Each multiplexer prefix setting (tmux, screen, zellij) in **Settings →
Connection → Multiplexer** now shows an example dialog when you tap to edit,
explaining every supported notation: `C-b`, `^b`, `C-Space`, `M-b`, `Alt-b`,
`0x02`, and bare literal characters.

### Settings reorganised
Multiplexer settings have moved from **Settings → Terminal** to **Settings →
Connection → Multiplexer** where they belong. Terminal settings now only
contains terminal display and input options.

---

## Wave 14 — PRE key multiplexer picker fixed

Tapping the **PRE** key when no multiplexer was detected would open a "Select
multiplexer" dialog but show nothing to tap — a dialog-builder conflict caused
the option list to be hidden behind the description text. The three choices
(tmux, screen, zellij) now render correctly, so you can set your multiplexer
type with a single tap and the PRE key will send the right prefix immediately.

---

## Wave 13 — Smoother scrolling, key polish, notification fixes

### Natural scroll direction
Scrolling is now standard: **swipe UP to see older terminal output** — the same
convention as JuiceSSH, Termux, and every other terminal on Android. If you
preferred the old direction (swipe down to see older), flip the toggle in
**Settings → Terminal → Reverse scroll direction**.

### Smooth terminal scrolling
Scrollback now glides continuously instead of snapping one full row at a time.
The underlying scroll position is tracked at sub-pixel precision and the canvas
is offset fractionally, so slow drags and flings both feel natural.

### Keyboard key polish
- **CTL and ALT** keys now show a solid green fill with dark text when latched —
  the old dim-alpha change was easy to miss; the green fill is unmistakable
- **CTL / TAB / ENT / ESC** reduced from 2× to 1.5× wide, and text is slightly
  larger, so the label fills the key without floating in empty space

### Notification disconnect fixed
Two bugs squashed:
- Tapping **"Disconnect"** in the notification now actually disconnects, even
  if the session dropped and reconnected since the notification appeared
- The notification now disappears (or shows "Disconnected" then auto-clears in
  30 s) reliably when a session ends — previously it could stick forever

---

## Wave 12 — Multiplexer PREFIX key, SSH config import, text selection

### PRE key for tmux / screen / zellij
The custom keyboard bar now has a dedicated **PRE** key (row 3, under ENT).
It sends the right prefix byte automatically:
- **Green** = multiplexer detected → tap to send C-b / C-a / C-g
- **Dim** = no multiplexer detected → tap to pick which one is running

The app detects your multiplexer by probing `$TMUX`, `$STY`, and
`$ZELLIJ_SESSION_NAME` on a background channel 2 seconds after you connect,
then re-checks every 30 seconds. Attach or detach tmux in your session and
the key updates automatically — no reconnect needed.

Per-type prefixes are now configurable in **Settings → Connection →
Multiplexer Prefixes** (defaults: tmux C-b, screen C-a, zellij C-g).

### SSH config import improvements
- **Keys resolve automatically** — import your `~/.ssh/config` after adding
  your SSH key to the Identities tab. TabSSH matches the `IdentityFile`
  filename against your stored key alias (e.g. `id_ed25519`) and links them
  without any manual editing.
- The import dialog warns clearly when a key couldn't be resolved and offers
  a direct "Identities" shortcut to import it.
- **Smart key naming** — when you import an SSH private key the Name field
  defaults to the comment embedded in the key file (e.g. `user@host`), and the
  Alias field defaults to the SSH naming convention (`id_ed25519`, `id_rsa_001`,
  etc.). Both are editable before import.
- `ServerAliveInterval` in your config is now per-connection and honoured at
  connect time instead of being ignored.

### Text selection & copy fixed
- Long-press context menu now reliably shows the Copy / Select All / Paste bar
  in all multi-tab configurations.
- Drag-to-select no longer jumps or clears when your finger touches the handle
  area below the highlighted text — the grab radius is now forgiving.

### Connection notifications
Notifications now show your connection **name** ("prod server") instead of the
raw IP address, making the notification tray useful when you have many servers.

### Mosh command presets
The connection editor now has a **Mosh server command** dropdown with common
presets (port range, IPv4/IPv6-only, custom path) plus a Custom option. The old
global setting that was silently ignored has been replaced.

---

## Wave 11 — Multi-host Dashboard redesign + bug fixes

### Multi-host Dashboard v2
- Completely redesigned dashboard with sysadmin-first layout. Each host
  card now shows CPU / MEM / DISK progress bars with dynamic color coding
  (green < 65 %, orange 65–84 %, red ≥ 85 %), live load averages
  (1 / 5 / 15 min), uptime, per-interface network rx/tx rates, and
  process count — everything a sysadmin needs at a glance.
- **Dashboard groups** are now completely independent from connection
  groups. Create named groups just for the dashboard (stored in local
  prefs, not the database). Drag hosts between groups via long-press
  context menu. Groups collapse/expand with a chevron.
- FAB → New Group; per-group ⊕ Add, ✎ Rename, ✕ Delete buttons.
- Monitor bell button on each card opens per-host alert threshold
  configuration without leaving the dashboard.

### Keyboard fixes
- ENTER key now sends correct `\r` in all terminal modes (fixes commands
  not executing on servers with strict line-ending requirements).
- Removed phantom FN / MENU keys from the on-screen keyboard row that
  were sending unintended escape sequences.

### Mosh behavior
- Mosh exit-code handling corrected — non-zero exits no longer
  incorrectly show "connection lost" banners when the user explicitly
  quit the remote shell.

### Bug fixes
- **Performance monitor**: last-selected host now persists correctly
  across screen rotations and fragment re-creations (Spinner restore
  race fixed).
- **Debug log toggle**: Settings → Logging now shows the toggle as ON
  for debug/dev builds where logging is always active, instead of
  displaying "Off" even though the logger was running.
- **SSH key auth in connection editor**: editing a connection that uses
  SSH key auth now correctly shows the key name in the spinner instead
  of the password field (async key-load race fixed).
- **Proxmox serial console**: "unable to find serial interface" no
  longer appears as terminal garbage. A clear error dialog now explains
  exactly how to add a serial port in Proxmox Hardware settings.
- **Proxmox VNC console stability** — three protocol bugs fixed that
  caused connections to fail immediately or corrupt the image stream:
  the vncproxy API call now includes `websocket=1` so Proxmox sets up
  WebSocket transport (without it the internal port only accepts raw
  TCP); VNC sessions now open in shared mode (ClientInit shared=1)
  instead of exclusive mode which could cause Proxmox to reject the
  session; corrupt or misaligned compressed rectangle data now triggers
  a clean disconnect instead of crashing with OutOfMemoryError.

## Wave 10 — Oracle Cloud Infrastructure (OCI) hypervisor support
- Fourth hypervisor target alongside Proxmox / XCP-ng / VMware. Path A
  onboarding only — import your existing `~/.oci/config` + `.pem`
  private key via the system file picker. Encrypted PEMs prompt for a
  passphrase; the imported key's MD5 fingerprint is round-tripped
  against the config's `fingerprint=` line before save so a
  mismatched key can never reach the API.
- Every request is signed with RSA-SHA256 per
  draft-cavage-http-signatures-08 (the variant Oracle's SDKs use). PEM
  + optional passphrase live in the Android Keystore under
  `oci_private_key_${id}` / `oci_passphrase_${id}` — never in the
  database.
- Manager screen lists Compute instances per tenancy: lifecycle state,
  shape, availability domain, public/private IP (resolved via the
  primary VNIC). Buttons: Start, Stop, Soft Stop, Reset, Reboot. No
  console — that needs OCI's bastion-over-SSH path which is its own
  thing.
- Region picker is seeded with the 34 current commercial regions
  (free-text always allowed; Oracle adds regions quarterly).
- Reject path: configs carrying `security_token_file=` are refused
  during import — those are 1-hour CLI-renewable session tokens with
  no upload renewal path.

## Wave 9 — Real Mosh via Termux
- The Mosh handoff dialog now detects **Termux** and offers a one-tap
  **"Open in Termux"** button. TabSSH dispatches `mosh-client` directly
  via Termux's RUN_COMMAND service — full UDP transport, real roaming,
  predictive echo. Requires Termux + `pkg install mosh` once + setting
  `allow-external-apps=true` in `~/.termux/termux.properties`.
- The dialog adapts to what's installed:
  - Termux not installed → "Install Termux" button (Play / F-Droid).
  - Termux without mosh → exact `pkg install mosh` instructions.
  - Both ready → one-tap launch.
- Future native bundling (mosh-client compiled into TabSSH itself) is
  scoped via `mosh/build-android.sh` — multi-session NDK cross-compile.

## Wave 8 — picking up deferred items
- **AWS EC2** inventory via SigV4 signing — paste an Access Key ID +
  Secret + Region as `AKID:SECRET:us-east-1` to import running instances.
- **GCP Compute Engine** — paste a service-account JSON; we sign a JWT
  locally and exchange it for a short-lived access token (compute.readonly).
- **Azure VMs** — paste `TENANT:CLIENT_ID:CLIENT_SECRET:SUBSCRIPTION_ID`
  (service-principal client-credentials).
- **FIDO2 / U2F detection (Alpha, untested)** — Settings → "FIDO2 Hardware
  (Alpha)" detects connected YubiKeys / SoloKeys / Nitrokeys via USB +
  reports NFC availability. **SSH auth via these keys is NOT yet wired** —
  JSch doesn't support `sk-*` SSH key types. This dialog confirms the
  device sees the hardware; full auth is a separate project.
- **SFTP multi-connection tabs** — in the SFTP browser, a chip strip lets
  you open additional connections (must already have an active SSH tab).
  Click a chip to swap which connection's remote pane is shown.

## Wave 2.X — Mosh + X11 (honest scope)
- **X11 forwarding** is real now. Toggle "X11 forwarding" on a connection;
  remote `xclock` / `xeyes` / `xfce4-terminal` / etc. will route their X11
  traffic to `localhost:6000` via JSch's X11 channel forwarding. **You
  need an X server on the device** — install **XServer-XSDL** (free, on
  F-Droid + Play) and start it before connecting. With XServer-XSDL on
  the default port, that's it.
- **Mosh handoff** (NOT real Mosh): a new **"Mosh handoff…"** menu item
  in the terminal runs `mosh-server new` over the live SSH session,
  parses `MOSH CONNECT <port> <key>`, and shows the user a ready-to-copy
  `MOSH_KEY=… mosh -p PORT user@host` command. Closing your TabSSH tab
  does NOT kill mosh-server — Mosh detaches and keeps listening on UDP.
  TabSSH itself does not speak Mosh's UDP wire protocol; pair this with
  an actual Mosh client (Termux's `mosh`, the official iOS Mosh app,
  etc.) to get true roaming.

## Wave 4 — speculative polish (in progress)
- **VNC host and libvirt/QEMU VM consoles now open as swipeable tabs**,
  right alongside your SSH sessions, instead of a separate full-screen
  viewer — swipe between them just like any other tab
- **Proxmox/XCP-ng/libvirt console tabs now protect graphical sessions from
  accidental swipes the same way VNC tabs do** — once a console switches into
  graphical mode, tab-switch swipes only trigger from the screen edge so a
  drag inside the display goes to the remote session instead; text-mode
  consoles are unaffected
- True 24-bit color rendering (fix latent crash on `SGR 38;2;R;G;B`)
- Cluster command results stream live as each host completes
- **Voice typing**: works out of the box — tap the mic on any voice-capable
  IME (e.g. Gboard); spoken text streams into the active terminal exactly
  like typed input. Nothing to enable.

## Wave 3 — polish ✅ COMPLETE
- Per-host color tags on connections (visible strip on cards & rows)
- Connection history view (most-recent-first, tap to reconnect)
- This What's New screen
- PIN code app lock (alongside biometric, FLAG_SECURE)
- Run port forwards without a terminal session (background tunnels)
- Auto-detect HTTP on a forwarded port and offer to open browser
- Compact 48dp bottom nav bar (preference toggle)
- Bluetooth keyboard polish: AltGr passes through correctly on EU layouts

## Wave 2 — Tier 2 features
- Snippet variables: `{?name:default|hint}` with per-(snippet,var) recall
- OpenSSH user certificate auth (`*-cert.pub` attached to a stored key)
- **Telnet (RFC 854)** alongside SSH — for network gear / console servers
- In-app theme editor (clone a base, tweak colors, live preview)
- Workspaces — save current open tabs as a named set, reopen later
- Command palette (Ctrl+Shift+K) and Quick switcher (Ctrl+Shift+J)
- Broadcast input — type once, mirror to selected tabs
- Split view — vertical 2-pane per tab (tap to focus)
- Remote shell history palette (Ctrl+R)
- FIDO2/U2F SSH — deferred until hardware testing

## Wave 1 — parity catch-up
- Reconnect dialog instead of silent auto-close on disconnect
- Per-host environment variables
- Find-in-scrollback over the Termux buffer
- SSH agent forwarding (per-host opt-in)
- Bulk import (CSV / JSON / PuTTY .reg / Terraform .tf)
- In-app remote text-file editor over SFTP
- chmod editing in SFTP (rwx checkboxes + live octal)
- SCP fallback (device → server) for systems without SFTP

For full git history see https://github.com/tabssh/android/commits/main
