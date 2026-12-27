# Project Audit

Started: 2026-12-27

## Pass 1: Security
- [x] Runtime permissions: notification, camera, and legacy storage requests did not consistently follow context, rationale, and permanent-denial settings paths — fixed in source and covered by policy/source tests.
- [x] SSH identity credentials: authentication fell back to the legacy Room password column — removed the runtime fallback, added an idempotent Keystore migration, sanitized backup/sync row paths, and added regression coverage for the migration and database-only credential rejection.
- [x] Hypervisor request paths: Xen Orchestra resource IDs and XCP-ng console refs/session IDs were interpolated into URLs — IDs now use encoded path/query segments, with console-injection regression coverage.
- [x] SSH identity storage: create/update ignored the secure-store Boolean result and could report success after a rejected Keystore write — writes are checked, failed create is rolled back, update remains unsaved, and policy regression coverage was added.
- [x] User-facing error surfaces: identity, tracker, VNC host, link, sync, log, cluster, and report screens interpolated exception text or used Toast-only failure feedback — sensitive details are logged only, with localized Snackbar/dialog/inline feedback and source-contract coverage.

## Pass 2: Code Quality
- [x] Preference state: permission-attempt flags were being introduced through raw SharedPreferences instead of the typed wrapper — moved to PreferenceManager and PreferenceRegistry.
- [x] Panes/tab cleanup: closing a pane synchronously stopped recording and tore down SSH transport on the UI thread; background bridge cleanup could clear listeners before `onDisconnected` reached Main — teardown now runs on IO, UI listener/emulator clearing is ordered on Main, queued pane cleanup is retained through tab removal, and a Robolectric callback-order test was added.

## Pass 3: Logic
- [x] Local SFTP denial: denial callbacks re-entered the permission request path instead of preserving the SAF/no-access state — fixed.
- [x] Notification settings: default-on preference made the switch appear enabled without OS permission — switch now reflects effective state and updates on permission results/settings return.
- [x] Proxmox manager: the API supported graceful guest shutdown, but the VM screen exposed only hard stop — added a separate confirmed shutdown action with localized progress and strings.
- [x] Proxmox VM-list flow: API failures were collapsed into an empty list, hiding network/auth errors as “no VMs” — failures now reach the manager's sanitized error-and-retry surface.
- [x] Proxmox serial-console flow: a username already containing its realm was sent as `user@realm@realm` in the termproxy first frame — a shared user-id normalizer now serves login and console auth, with a regression test.
- [x] XCP-ng/Xen Orchestra VM-list flows: transport or API failures were returned as empty lists and rendered as zero VMs — both clients now propagate errors to the manager retry surface.
- [x] VMware VM-list flow: API failures were returned as an empty list and rendered as zero VMs — failures now reach its mapped error-and-retry surface.
- [x] QEMU/libvirt domain list: `virsh list --all` did not capture stderr or recognize a remote diagnostic, so a failed command could be parsed as an empty domain list — stderr is captured and checked with the existing anchored diagnostic rule, with a regression test.
- [x] OCI instance list: a failed HTTP page returned accumulated/empty instances as if refresh succeeded, and manager errors rendered exception text — HTTP failures now throw into the retry path and both connect/refresh errors use the friendly error mapper, with status-policy regression coverage.
- [x] Hypervisor snapshots: Proxmox and Xen Orchestra failures were converted to empty lists, so the manager treated unavailable snapshots as a successful empty result — failures now propagate and each hypervisor snapshot error state offers a localized retry action; contract coverage was added.
- [x] Cloud inventory and live state: five providers stopped pagination when their required response array was missing, rendering malformed provider responses as empty accounts — a shared required-array parser now throws a localized error while preserving legitimate empty arrays, with regression coverage.
- [x] Cloud live-list UI: network failures produced a toast without a retry control, and cloud operation errors could expose raw exception text — added an explicit retry state, replaced exception text with localized errors, and added retry contract coverage.
- [x] Cloud action URLs: provider-returned IDs were interpolated into path strings in Azure, GCP, Scaleway, and UpCloud — each ID is now appended as one encoded path segment; power and restart failures have an explicit retry dialog and URL encoding coverage.
- [x] Host action errors: VNC connect and VNC/Telnet delete errors exposed raw exception text and lacked a retry path; the shared host actions now use a localized Retry snackbar, including connection deletion.
- [x] Network error surfaces: performance-monitor SSH and virt-viewer VNC connection failures showed raw exception text or Toast-only feedback; both now offer localized Retry, and virt-viewer retry reuses the same saved profile.
- [x] OCI compartment and instance IDs entered request query parameters without the OCID guard used for path segments — list and VNIC lookups now validate every OCID before issuing requests; helper coverage rejects malformed values.

## Pass 4: Documentation
- [x] IDEA.md: bundled-assets header was a fourth top-level section and user flows/permission justifications were incomplete — corrected.
- [x] README.md, CHANGELOG.md, and in-app What's New: startup permission instructions were inaccurate and permission-flow changes were undocumented — corrected.
- [x] IDEA.md foreground services: the SSH 31-second idle-stop exception was not recorded — documented the 30-second notification timeout dependency and cancellation on new/connecting work.
- [x] Accessibility announcements: dynamic strings reached TalkBack with markup intact — announcements now convert markup to plain text, with a regression test; terminal node content comes from rendered screen text.

## Pass 5: Spec Compliance
- [x] PART 7 layout regression test used 1300dp instead of the required 1280dp and missed some visible text surfaces — corrected.
- [x] PART 3 output placement: an ignored 27 MB Gradle `build/` directory remained under `deps/termux-terminal-emulator` — removed the generated dependency build tree; module outputs belong under the project temp root.
- [ ] PART 3 temp-root contract: prior ignored CMake/native outputs were removed, but GitHub/Gitea/Forgejo and GitLab workflows still derive `/tmp/tabssh/android` from repository identity instead of the IDEA-based stable `/tmp/tabssh/tabssh`; workflow files are owned by the primary agent.
- [x] TODO.AI.md ML-DSA dependency note cited stale JSch release data — updated with verified current artifact and PR status.

## Pass 6: Code Flow Trace
- [x] Permission-state keys now flow through PreferenceManager and remain excluded from explicit backup/sync allowlists — documented in IDEA.md.
