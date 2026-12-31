# TabSSH Android — Project Rule Overrides

> Project-specific overrides to AI.md and the global `~/.claude/CLAUDE.md`.
> **Precedence: SPEC.md > AI.md > global CLAUDE.md.** This file exists only to
> record rules that *must* differ from those specifications. Anything not listed
> here follows AI.md unchanged.
>
> Every entry cites the rule it overrides and the evidence for the deviation, so a
> reviewer can re-verify rather than trust the summary. Update this file whenever
> one of these behaviours changes — and delete the entry when the deviation ends.

---

## 1. Infra TLS does not use leaf-certificate pinning

**Overrides:** AI.md PART 6 → Hardening defaults (certificate/host trust) and
PART 9 → TLS & trust — the general TOFU, trust-all, and certificate-pinning rules.

**Project behaviour:** `HypervisorTrustManagerFactory` does not capture or enforce
leaf-certificate pins. REST `verifySsl=true` uses OkHttp's platform CA-chain and
hostname checks; `verifySsl=false` keeps TLS encryption but accepts any non-empty
peer chain and skips hostname validation. Hypervisor console TLS also remains
encrypted but skips certificate validation. SSH connections independently verify
host keys through the app's known-hosts store. Old `pinnedCertSha256` database fields
remain for backward-compatible schema/import handling and are ignored by TLS clients.

**Why the override holds:** infrastructure providers and self-managed hypervisors can
rotate or replace leaf certificates independently of the SSH server identity. Requiring
users to approve every certificate change creates a recurring interruption and makes
the certificate a misleading identity signal. SSH sessions continue to use their
host-key verification flow. HTTPS-only APIs have no SSH host key on that transport;
their configured `verifySsl` option therefore controls platform certificate checks,
with the default off to support self-signed appliances.

**Accepted residual risk:** an HTTPS-only connection with `verifySsl=false` and a
hypervisor console connection has no server identity check at the TLS layer. This is
the explicit compatibility choice for private infrastructure; credentials and
requests remain encrypted in transit, but a network attacker able to intercept that
connection could impersonate the endpoint.

**Already documented:** IDEA.md records the same behavior and distinction between
SSH host identity and HTTPS certificate validation.

---

## 2. `verifySsl` defaults to off on hypervisor profiles

This remains the accepted per-profile default described in IDEA.md. OCI cloud API
clients default to `verifySsl=true` and therefore use normal platform CA and hostname
verification without pinning an individual leaf certificate.

---

## 3. Cleartext traffic is permitted by wildcard, not scoped to private ranges

**Overrides:** AI.md PART 9 → TLS & trust, Local-network-class exception — which
permits a cleartext exception *"scoped to private/link-local IP ranges only (RFC 1918
+ link-local, never a wildcard, never a public-internet domain)"* — and the same
section's `cleartextTrafficPermitted="false"` default.

**Project behaviour:** `app/src/main/res/xml/network_security_config.xml` sets

```xml
<base-config cleartextTrafficPermitted="true">
```

A **base-config** wildcard: cleartext is permitted to every host, including
public-internet domains, in **all build variants** (there is no `app/src/debug/res`
override, so this is not a debug-only exception either).

**Why the override holds:** cleartext must stay permitted at all, because
hypervisor and cloud endpoints are user-configured and may be plain-HTTP consoles on
a private network. The RFC 1918 scoping AI.md prescribes, however, cannot express
this app's requirement: those endpoints are reached by *hostname* as typed by the
user, and a user-configured endpoint may resolve to a public address. Scoping to
literal IP ranges would break exactly the configurations the exception exists to
serve.

**Accepted residual risk:** a cleartext request to a public-internet host is not
blocked at the platform layer. Mitigation is at the product layer rather than the
network layer — the user must explicitly configure the host, and no first-party
TabSSH service is ever reached over cleartext.

**Already documented:** IDEA.md → Trust boundaries and the XML's own comment record the departure
from the PART 9 ban. Neither addresses the scoping clause; this entry does.

---

## 4. `make check` runs ktlint and Android Lint, not `detekt`

**Overrides:** AI.md PART 0 → Kotlin Style & Idioms — *"`detekt` runs in `make check`
for static analysis (complexity, unused code, magic numbers) … both gate every
commit"* — repeated in PART 0 → ALWAYS DO, PART 1 → Commit workflow step 2, the
`check` row of PART 4 → Make targets and the CI row of PART 12. Only `detekt` is
overridden; `ktlint` is gated as AI.md requires.

**Project behaviour:** the Makefile's `check` target runs:

```
./gradlew kspDebugKotlin compileDebugKotlin lintDebug ktlintCheck testDebugUnitTest processDebugResources --no-daemon --build-cache
```

`ktlintCheck` (ktlint 1.8.0 through the `org.jlleitschuh.gradle.ktlint` plugin,
configured in `app/build.gradle`) checks every Kotlin file against
`app/ktlint-baseline.xml`, so only new violations fail. `detekt` appears nowhere in the
repository. The static-analysis gate beyond ktlint is Android Lint, configured in the
`lint {}` block of `app/build.gradle` with `abortOnError true` and the security checks
explicitly promoted: `SecureRandom`, `TrustAllX509TrustManager`, `BadHostnameVerifier`,
`SSLCertificateSocketFactoryCreateSocket`.

**Why the override holds:** detekt 1.23.x targets Kotlin 2.0 and the 2.0 line is alpha
only. Alpha.8 is tested with Kotlin 2.5.0, Gradle 9.9.4 and AGP 9.5.3, matching this
project's maintained toolchain. The project keeps the gate on stable tooling and
revisits the override when a stable detekt 2.x release supports the maintained image.

**Consequence to be aware of:** complexity, unused-code and magic-number findings, the
categories AI.md assigns to `detekt`, are not gated. Android Lint covers part of the
unused-code category only.

**Reconsider if:** a stable detekt 2.x release supports this Kotlin, Gradle and AGP
combination.

---

## 5. Gate override when the hook misfires

**Overrides:** the global rule to ask before bypassing a hook block.

`enforce-test-lint-gate.sh` intermittently fails to register a genuinely passing
`make check` / `make test` (upstream `anthropics/claude-code#6305`). When that
happens and the run exited 0 in the current session, use
`TEST_LINT_GATE_OVERRIDE=1 gitcommit --dir … all` without asking. It never skips
a failing or not-yet-run gate. Full text: `.claude/memory/gitcommit_gate_override.md`.

---

## 6. One-time hard reset and breaking backup/sync formats

**Overrides:** AI.md PART 5 → Schema changes and No Migrations, for this
breaking reset baseline; AI.md PART 10 → Backup/export, which requires reading
a prior backup version; AI.md PART 5's requirement to keep `ssl/`, `tor/`,
`i2p/` and the audit log during reset; and IDEA.md's shared-format compatibility
promise for older TabSSH sibling clients. This SPEC explicitly deletes the
Room database, so the database-backed audit log is deleted with it.

**Project behavior:** `app_reset` is enabled and the reset cutoff is
`202701010400`. BuildConfig derives `APP_RESET`, `APP_RESET_CUTOFF` and
`TABSSH_SPEC_VERSION` from this section and the current AI.md. Startup checks
`app.spec_version` in
`Application.onCreate()` before WorkManager, Room or another preference reader
is initialized. An install with no record and no database is fresh: it is not
wiped and records the current specification version whether reset is enabled
or not. An older record or a missing record with an existing database triggers
the reset once when enabled; with reset disabled, an existing install's record
is left unchanged. An in-progress marker kept in no-backup storage makes an
interrupted reset repeat safely; the record store is replaced last, atomically,
with the current version.

The reset deletes app Keystore entries, app databases including WorkManager,
all settings and other preference files, app-private files, no-backup data,
cache, code cache, app-specific external files/cache/media and device-protected
storage. It preserves existing `ssl/`, `tor/` and `i2p/` directories. The audit
log is part of Room and is deleted with the database under this SPEC override.
Exports and files selected through SAF or shared storage are untouched. Users
must recreate profiles, identities, keys, accounts, settings and credentials;
there is no backup to restore after this reset.

The Room database starts at schema version 1 with no historical migration
chain. AI.md's No Migrations rule remains in force until the user declares a
migration era at a named specification version; incompatible schema changes
move the reset cutoff while reset remains enabled. Backup version 5 is the only
readable archive version; versions 3 and 4 are rejected. Encrypted SAF sync
uses `TABSSH_SYNC_V4` and payload `formatVersion` 3; earlier encryption and
payload versions are rejected. Older Android, Desktop and Web clients cannot
exchange backups or sync packages with this version. Current-format clients
remain compatible with these new versions.

**Why the override holds:** active settings, profile fields, storage records,
credential handling, backups and sync contracts are changing together during
development. Preserving the previous database or accepting old wire formats
would retain incompatible state and semantics. This is an explicit breaking
change; release notes and the UI must state what is deleted, what remains, and
that previous backups and sync files cannot restore the erased data.

**Reconsider if:** a later product decision requires preserving user data or
cross-version backup/sync compatibility. The applicable AI.md requirements
must be restored and a versioned migration era declared before migration work.

## App reset

app_reset: true
reset_cutoff: 202701010400
set_by: specification
