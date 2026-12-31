# Project Audit

Started: 2026-12-27

## Pass 1: Security
- [x] Runtime permissions: notification, camera, and legacy storage requests did not consistently follow context, rationale, and permanent-denial settings paths — fixed in source and covered by policy/source tests.
- [x] SSH identity credentials: authentication fell back to the legacy Room password column — removed the runtime fallback and sanitized backup/sync row paths. The former Keystore migration and its test were later removed under the current No Migrations reset; database-only credential rejection coverage remains.
- [x] Hypervisor request paths: Xen Orchestra resource IDs and XCP-ng console refs/session IDs were interpolated into URLs — IDs now use encoded path/query segments, with console-injection regression coverage.
- [x] SSH identity storage: create/update ignored the secure-store Boolean result and could report success after a rejected Keystore write — writes are checked, failed create is rolled back, update remains unsaved, and policy regression coverage was added.
- [x] User-facing error surfaces: identity, tracker, VNC host, link, sync, log, cluster, and report screens interpolated exception text or used Toast-only failure feedback — sensitive details are logged only, with localized Snackbar/dialog/inline feedback and source-contract coverage.
- [x] Crash report surfaces: trace and thread metadata could pass through the Intent, logs, and UI without complete masking — trace and thread names are sanitized before storage/Intent use and again before display/copy; logger output is masked, with credential regression and surface-contract coverage.

## Pass 2: Code Quality
- [x] Preference state: permission-attempt flags were being introduced through raw SharedPreferences instead of the typed wrapper — moved to PreferenceManager and PreferenceRegistry.
- [x] Panes/tab cleanup: closing a pane synchronously stopped recording and tore down SSH transport on the UI thread; background bridge cleanup could clear listeners before `onDisconnected` reached Main — teardown now runs on IO, UI listener/emulator clearing is ordered on Main, queued pane cleanup is retained through tab removal, and a Robolectric callback-order test was added.
- [x] Terminal immediate-EOF lifecycle: both terminal readers could finish before their launched Job was assigned, leaving stale state or inverted connected/disconnected callbacks — read jobs are assigned before start, connected notifications are ordered before reading, and Robolectric immediate-EOF callback/state regressions were added.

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
- [x] Xen Orchestra backup and infrastructure lists: failed HTTP, empty response, and parse/network errors could render as valid empty collections — backup jobs/runs and pool/host list methods now throw into their existing retry/error surfaces, with regression contract coverage.
- [x] XCP-ng VM references: a successful but malformed `VM.get_all` response could be parsed as a valid empty VM list — required array shape is now checked separately from optional console-reference arrays, with regression contract coverage.
- [x] Hypervisor console startup lifecycle: fixed 500 ms waits could return a not-yet-opened WebSocket, and cancellation or failed startup could leave an unowned transport running — managers now await the actual upgrade with a bounded timeout and clean up transports unless ownership is handed off; regression contract coverage was added.
- [x] Hypervisor console activity callbacks: queued disconnect/strategy/graphical callbacks could touch Proxmox/XCP-ng screens after teardown — activities detach listeners on destroy and callback bodies check activity liveness before UI access.
- [x] Cloud inventory and live state: five providers stopped pagination when their required response array was missing, rendering malformed provider responses as empty accounts — a shared required-array parser now throws a localized error while preserving legitimate empty arrays, with regression coverage.
- [x] Cloud live-list UI: network failures produced a toast without a retry control, and cloud operation errors could expose raw exception text — added an explicit retry state, replaced exception text with localized errors, and added retry contract coverage.
- [x] Cloud action URLs: provider-returned IDs were interpolated into path strings in Azure, GCP, Scaleway, and UpCloud — each ID is now appended as one encoded path segment; power and restart failures have an explicit retry dialog and URL encoding coverage.
- [x] GCP graceful restart: polling returned failure when the instance still reported `RUNNING` after an accepted stop request — polling now waits through running and transitional states until `STOPPED`/`TERMINATED` or timeout, with state coverage added.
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
- [x] PART 8 foreground-service behavior: SSH/VNC keep-alive services used `specialUse` despite the spec mapping live connections to `dataSync`, and VNC's idle sweep exceeded the stop grace period — updated manifest permissions/types and IDEA permission/platform-limit documentation; both services stop on Android's dataSync `onTimeout` callback, and the VNC sweep is bounded by the 30-second grace period, with regression assertions.
- [x] PART 8 periodic work: the boot receiver restored only host monitoring and renewal reminders — it now re-registers container updates, app updates and periodic sync as well, with receiver contract coverage.
- [x] PART 7 cloud manager feedback: account and instance actions used Toast for ordinary success/error feedback — setup failures now use a blocking Material dialog, errors use the shared Snackbar path, and successful actions use a Snackbar; a source-contract test rejects Toast regressions.
- [x] PART 7 cloud operation submission: start/stop/restart actions could launch concurrent requests without in-flight feedback — added a shared single-flight guard and progress indicator with cleanup on success, failure, and cancellation, plus source-contract coverage.
- [x] PART 7 hypervisor manager feedback: Proxmox, VMware, libvirt, and OCI action confirmations used Toast for ordinary feedback — action and connection feedback now uses Snackbar, libvirt snapshot form validation uses a dialog, and a source-contract test guards all four managers.
- [x] PART 9 live inventory: cloud and hypervisor manager pages rendered remote responses directly instead of reading the local store — per-device Room caches are keyed to saved cloud accounts/hypervisor profiles, all five hypervisor provider groups render decoded DAO rows after transactional refresh, FK cascades and IDEA no-sync/no-backup ownership remain. The historical migration chain and schema exports were later replaced by a version 1 baseline with `DatabaseBaselineTest` coverage under the current No Migrations reset.
- [x] PART 3 output placement: an ignored 27 MB Gradle `build/` directory remained under `deps/termux-terminal-emulator` — removed the generated dependency build tree; module outputs belong under the project temp root.
- [x] PART 3 temp-root contract: GitHub, Gitea, Forgejo, GitLab, and Jenkins resolve each run directory through `scripts/resolve-project-temp.sh`, which reads the stable `internal_name` from IDEA.md and appends a validated run suffix; Gradle and native outputs stay under that project temp root.
- [x] PART 3 F-Droid output placement: relative R8 seed/usage/mapping paths wrote into `app/build` — Gradle now generates the F-Droid ProGuard rules with absolute destinations under the project-temp build directory; the F-Droid release build passes and leaves no build directory in the checkout.
- [x] PART 4 Docker memory: `DOCKER_MEM` defaulted to 16 GB instead of the specified 8 GB — aligned the Makefile default to 8 GB and re-ran `make check` successfully under that limit.
- [x] TODO.AI.md ML-DSA dependency note cited stale JSch release data — updated with verified current artifact and PR status.

## Pass 6: Code Flow Trace
- [x] Permission-state keys now flow through PreferenceManager and remain excluded from explicit backup/sync allowlists — documented in IDEA.md.

## Remaining Coverage

- [ ] The complete line-by-line walk of AI.md PARTS 2–14 is unfinished. Remaining traces include provider-specific transport/auth/timeout/cancellation behavior for cloud and hypervisor APIs, and hypervisor operations beyond the targeted fixes recorded above.
- [ ] The Web server sync contract remains blocked because the sibling server has no sync routes; the Android app has no server-rendered pages or routes to update.
- [ ] ML-DSA key support remains blocked on a released upstream JSch implementation; the existing TODO entry records the dependency and required follow-up.
