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
only (alpha.8 needs Gradle 9.9 and AGP 9.5; this build is on Gradle 8.14.5 and AGP
8.13.2, Kotlin 2.4.21). It cannot run against this toolchain. The block is logged in
`TODO.AI.md` and ends when a stable detekt release supports the toolchain.

**Consequence to be aware of:** complexity, unused-code and magic-number findings, the
categories AI.md assigns to `detekt`, are not gated. Android Lint covers part of the
unused-code category only.

**Reconsider if:** a stable detekt 2.x release supports this Kotlin, Gradle and AGP
combination.

---

## 5. Commit path and pre-commit gate

**No override** — recorded to prevent a misread of the global rules. Two things
here look like deviations and are not.

**Commit format:** the global `~/.claude/CLAUDE.md` directs that `COMMIT_MESS` be
written in the upstream's commit-log style, "never our emoji format" — but that
rule sits under **External Contributions** and applies to forks, PRs, and fixes to
third-party repos we do not own. TabSSH is our own project, so the emoji format
applies: `{emoji} Title (≤64 chars) {emoji}` + blank line + body + `- path: change`
bullets per file, per `gitcommit_conventions.md`, matching the repo's history.

**Standing gate override:** `enforce-test-lint-gate.sh` intermittently fails to
register a genuinely passing `make check` / `make test` in this project (upstream
`anthropics/claude-code#6305`). When that happens *and* `make check` or `make test`
has actually been run and exited 0 in the current session, run
`TEST_LINT_GATE_OVERRIDE=1 gitcommit --dir … all` without asking first.

This relaxes nothing else: the pass must be real and verified, never a way to skip a
failing or not-yet-run test/lint pass, and every other confirm-before-destructive-op
rule applies unchanged. Full text: `.claude/memory/gitcommit_gate_override.md`.

---

## Verified compliant — no override needed

Checked against AI.md and found to match; recorded here so a future reviewer does
not re-open them:

| Area | Rule | Evidence |
|---|---|---|
| Docker image | `casjaysdev/android:latest` (AI.md PART 4 → Toolchain image) | `Makefile` `BUILD_IMAGE`, IDEA.md → Toolchain |
| SDK levels | minSdk 24 / targetSdk 34 / compileSdk 35 | `app/build.gradle` `compileSdk`, `minSdk`, `targetSdk` |
| App identity | `io.github.tabssh`, frozen | `app/build.gradle` `applicationId` |
| DI | manual DI on the `Application` (AI.md PART 2 → Dependency injection) | no Hilt/Koin in `build.gradle`; no service locators |
| HTTP client | one client app-wide (AI.md PART 9 → HTTP client) | OkHttp only, zero Ktor/Retrofit |
| Clipboard clear | ownership-checked, never blind (AI.md PART 6 → Hardening defaults) | `ClipboardHelper.scheduleClearIfRequested`, label-matched |
| Logger masking | credential patterns sanitized (AI.md PART 6 → Hardening defaults) | `Logger.kt` `RE_*` patterns, `sanitizeForPublic()` |
| Storage permission | file-manager-class exception, lazy + justified (AI.md PART 2 → Runtime permissions) | manifest + IDEA.md → Permission justifications |
| No Play Services | never a dependency (AI.md PART 0 → NEVER DO) | `app/build.gradle` dependencies (no Play Services comment) |
| Exported components | individually justified, extras validated | `LinkHandlerActivity` class doc (Security paragraph) |
| Licensing | attribution for borrowed code | `LICENSE.md` → Third-Party Software Licenses (Termux Terminal Emulator), Acknowledgments |
| Host toolchain | never install SDK/Gradle/JDK on host (AI.md PART 0 → No Host Toolchain) | enforced by PreToolUse hook |

---

## 6. R8 is pinned separately to match Kotlin metadata

**Overrides:** AI.md PART 4 → Versions — the Kotlin/AGP/Gradle toolchain follows the
maintained image's compatible versions.

**Project behaviour:** Kotlin remains 2.4.21, AGP 8.13.2, and Gradle 8.14.5 as
declared in `IDEA.md`; `settings.gradle` supplies R8 9.1.31, the first published
patch meeting the 9.1.29 minimum. AGP 8.13.2 bundles
R8 8.13.19, which emits Kotlin metadata parsing errors against Kotlin 2.4 during
release minification. Android's compatibility table requires R8 9.1.29 for
Kotlin 2.4. The override is pinned and applies to provider and F-Droid release
minification.

**Why the override holds:** upgrading AGP would also require changing the pinned
Gradle wrapper and validated build image; using the documented R8 override keeps
the current toolchain while matching Kotlin's metadata format.
