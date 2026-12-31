# {PROJECT_NAME} Android Application Specification - 0.0.202612311544

**Name**: {project_name}

**About this file:** `AI.md` is the complete, authoritative specification for this Android project.

**Note:** `{PROJECT_NAME}` and `{project_name}` in this file are reference tokens, not setup-time text replacements. Their values are resolved from `IDEA.md ## Project variables` while `AI.md` remains read-only.

---

# PROJECT DESCRIPTION

**See `IDEA.md` for project-specific details.**

---

# SOURCE OF TRUTH AND IDEA.md PRECEDENCE

**See `IDEA.md` for features, data models, and business rules.**

IDEA.md is the project PLAN. AI.md (this file) is the authoritative baseline; an explicit project-specific rule in SPEC.md overrides that baseline within its stated scope.

| File | Role | Update When |
|------|------|-------------|
| **AI.md** | Authoritative implementation baseline (read-only) | No — use SPEC.md for an explicit project-specific rule override |
| **SPEC.md** | Explicit project-specific rule overrides and technical contracts for IDEA.md features this specification does not define — created only when a rule must differ from this baseline or a feature needs its contract. May be empty. An explicit override wins only within its stated scope. | When a project rule must differ from this specification or an IDEA.md feature needs a technical contract |
| **IDEA.md** | PROJECT PLAN - must follow AI.md | Features change, project variables change |

**Rule hierarchy:** explicit project-specific rules in SPEC.md > the AI.md baseline within that stated scope > any global tool configuration (`~/.claude/`, `~/.codex/`, `~/.agents/` and the like). Where SPEC.md says nothing, AI.md is authoritative.
**Rule:** If AI.md and IDEA.md conflict, AI.md wins. Fix IDEA.md.

## IDEA.md Required Layout

**Every IDEA.md MUST have exactly these three top-level sections, in this order. For the fillable IDEA.md template, see PART 14 → "IDEA.md REFERENCE".**

```markdown
## Project description

(Full project description — what the app is, who uses it, what problem it solves.)

## Project variables

(All project variables in `key: value` form. Required keys at minimum: `project_name`,
`project_org`, `internal_name`, `internal_org`. Android apps add `app_id`, `min_sdk`,
`ui_toolkit`, `store_targets`, and the `### Applicability` matrix — see PART 14; `di`,
`form_factors` and `license` are optional and have defaults.)

Example:

    project_name:  notes
    project_org:   casjay
    # STABLE — set at first-time setup; change only on an explicit rename or fork reset
    internal_name: notes
    # STABLE — set at first-time setup; change only on an explicit rename or fork reset
    internal_org:  casjay
    app_name:      Notes
    app_id:        io.github.casjay.notes
    min_sdk:       24

## Business logic

(Full business spec — the WHAT, not the HOW. Features, user flows, permission
justifications, trust boundaries, abuse cases, form factors, store targets,
and any exceptions.)
```

**Rules for `## Project variables`:**
- One variable per line: `key: value`
- Keys are **lower_snake_case** only
- The setup flow renders `{KEY_UPPER}` automatically by uppercasing the lowercase key
- Never guess values: use commands and existing files
- If a placeholder referenced by AI.md has no entry in `## Project variables`, setup MUST stop and ask instead of inventing a value

**Rules for `## Business logic`:**
- It MUST define the actual product scope for THIS app - not generic boilerplate
- It MUST state which form factors and store targets apply
- It MUST define user flows, stored data, trust boundaries, abuse cases, and platform constraints
- If a security-sensitive choice is intentionally allowed, the reason MUST be documented there
- `### Terminology` is REQUIRED when the project has words of its own, or gives a common word a narrower meaning; otherwise it is omitted. It is a table: `Term`, `Meaning` (one sentence), `Not` (words never used for it). One concept has one term, used exactly in code, commands, config keys, English UI text and docs. It never changes what a term of AI.md means and never renames what AI.md names; a project that shows users another word for one of those declares that label here.

## Migrating Existing `CLAUDE.md` Into `IDEA.md`

**If a repository already has a pre-existing `CLAUDE.md` or `.claude/CLAUDE.md` with real project details, those project details MUST be migrated into `IDEA.md`.**

**What belongs in `IDEA.md`:**
- project description / elevator pitch
- project-specific terminology (under `### Terminology`)
- project variables that can be expressed as `key: value`
- business logic, roles, flows, constraints, trust boundaries, abuse cases, and security exceptions

**What does NOT belong in `IDEA.md`:**
- generic Claude/Copilot usage instructions
- loader boilerplate whose job is only to point at `AI.md`
- duplicated global implementation rules that already live in `AI.md`
- stale code snippets, one-off notes, or tool chatter with no business/spec value

**Migration rules:**
1. Read existing `CLAUDE.md` and `.claude/CLAUDE.md` first - never overwrite blindly
2. Extract valid project-specific content and reorganize it into the required `IDEA.md` layout
3. Normalize discovered variables into lower_snake_case `key: value` entries
4. If `internal_name` cannot be proven, initialize it to `project_name` on first migration and treat it as stable after that. Do the same for `internal_org` ← `project_org`.
5. If statements from `CLAUDE.md` or `.claude/CLAUDE.md` conflict with `AI.md`, `AI.md` wins
6. After migration, keep root `CLAUDE.md` and/or `.claude/CLAUDE.md` only as short efficient loaders and keep the real plan/spec in `IDEA.md`, and mirror the final root `CLAUDE.md` content into `AGENTS.md` as a real file copy (never a symlink)
7. Never silently discard meaningful project-specific content; migrate it, trim it, or explicitly ask where it belongs

---

# 🆕 FIRST-TIME PROJECT SETUP

**`AI.md` is a read-only specification. Project-specific values live in `IDEA.md ## Project variables`, and the placeholders in this file are resolved from there.**

## Detecting Unconfigured Project Setup

```bash
# Project is not configured until IDEA.md exists and has required variables
[ ! -f IDEA.md ] && echo "SETUP NEEDED - IDEA.md missing"

have_name=$(grep -cE '^project_name:[[:space:]]*.+$' IDEA.md 2>/dev/null || echo 0)
have_org=$(grep -cE '^project_org:[[:space:]]*.+$' IDEA.md 2>/dev/null || echo 0)
have_internal=$(grep -cE '^internal_name:[[:space:]]*.+$' IDEA.md 2>/dev/null || echo 0)
have_appid=$(grep -cE '^app_id:[[:space:]]*.+$' IDEA.md 2>/dev/null || echo 0)

[ "$have_name" -eq 0 ] || [ "$have_org" -eq 0 ] || [ "$have_internal" -eq 0 ] || [ "$have_appid" -eq 0 ] && \
  echo "SETUP NEEDED - IDEA.md project variables incomplete"
```

## Auto-Detecting Project Values

| Value | Primary Source | Fallback |
|-------|----------------|----------|
| `{project_name}` | IDEA.md `## Project variables` | The git remote (`git remote get-url origin`), then `basename "$PWD"` |
| `{project_org}` | IDEA.md `## Project variables` | The git remote (`git remote get-url origin`), then `basename "$(dirname "$PWD")"` |
| `{internal_name}` | IDEA.md `## Project variables` (set at first run; reset only on an explicit rename or fork) | First-time setup: copy from `{project_name}` |
| `{internal_org}` | IDEA.md `## Project variables` (set at first run; reset only on an explicit rename or fork) | First-time setup: copy from `{project_org}` |
| `{app_id}` | IDEA.md `app_id:` — frozen at first setup, never re-derived | New app: derive `io.github.{internal_org}.{internal_name}` once at first setup and store it; existing app: read `applicationId` from `app/build.gradle` and freeze it |
| `{app_id_path}` | **Derived (not stored)**: `{app_id}` with dots replaced by slashes, e.g. `com/example/app` | Recompute whenever `{app_id}` changes; never store separately |

**Detection commands (use commands — never guess):**
```bash
project_name=$(basename "$PWD")
project_org=$(basename "$(dirname "$PWD")")
internal_name="$project_name"
internal_org="$project_org"
app_id="io.github.${internal_org}.${internal_name}"
```

**Why a separate `{internal_name}`:** if a project renames itself later, the new name applies to user-visible places (app label, docs, repo). But `{internal_name}` — and therefore `{app_id}` — stays fixed across a rename. **An Android `applicationId` can NEVER change after first release**: changing it publishes a different app, orphans every install, and breaks updates. `{app_id}` is the single most immutable value in an Android project. On a fork, reset `{app_id}` (and `{internal_*}`) at first setup so the fork installs as its own app instead of colliding with the upstream.

**Existing-app rule:** when this spec is dropped into an app that already shipped, the real `applicationId` from `app/build.gradle` WINS over the derived value — record it in IDEA.md as `app_id:` and never derive again.

## First-Time Setup Flow

```
AI reads AI.md for the first time
│
├─► Check: Does IDEA.md exist with required `## Project variables` entries?
│   │
│   ├─► NO (setup needed)
│   │   ├─► 1. Read IDEA.md / existing CLAUDE.md for values; fall back to
│   │   │      directory-structure commands — never guess
│   │   ├─► 2. Existing app? Read applicationId, minSdk from
│   │   │      app/build.gradle — the shipped values always win
│   │   ├─► 3. Confirm with user: "Project: {project_name}, Org: {project_org},
│   │   │      App ID: {app_id} - correct?"
│   │   ├─► 4. Create/complete IDEA.md `## Project variables`
│   │   └─► 5. Proceed with the task using resolved values
│   │
│   └─► YES: resolve placeholders from IDEA.md and proceed
```

---

# 📑 PART INDEX

Load PARTs on demand with `grep -n "^# PART N" AI.md` — never read this file end to end.

| PART | Title |
|------|-------|
| 0 | CRITICAL RULES - READ FIRST |
| 1 | PROJECT FILES & GOVERNANCE |
| 2 | ANDROID APPLICATION MODEL |
| 3 | PROJECT STRUCTURE |
| 4 | TOOLCHAIN, BUILD & DOCKER |
| 5 | STORAGE & DATABASE |
| 6 | SECURITY & CRYPTO |
| 7 | UI, THEMING, ACCESSIBILITY, I18N |
| 8 | NOTIFICATIONS, SERVICES, BACKGROUND WORK |
| 9 | NETWORK & CONNECTIVITY |
| 10 | BACKUP, RESTORE & SYNC |
| 11 | TESTING & EMULATORS |
| 12 | CI/CD WORKFLOWS |
| 13 | RELEASE, SIGNING & F-DROID |
| 14 | IDEA.md REFERENCE |

---

# PART 0: CRITICAL RULES - READ FIRST

## THIS IS A STRICT SPECIFICATION - NOT GUIDELINES

- Every item in this specification MUST be followed exactly unless explicitly marked optional
- This is not a suggestion document
- There are no silent exceptions
- If the spec says X, do X - not "improved X"
- If a requirement is clear but seems suboptimal, follow it and flag the concern for review. If it remains ambiguous or contradictory after reading its owning PART and applicable IDEA.md/SPEC.md sections, stop the affected work, tell the user what conflicts and ask how to proceed. Never invent an interpretation or silently deviate.

## ⚠️ CRITICAL: Align the Form, Keep the Function ⚠️

**Bringing a project in line with this spec changes HOW a feature is built, never WHAT it does.**

- When a rule here conflicts with existing behavior, change the form (markup, class, file, route or screen name, where it lives, which library) and keep the function. Example: a section this spec moves off the home page or main screen goes where the spec puts it (an about page, a settings screen); it is not deleted
- A prohibition or a closed list in this spec ("never", "only", "the complete list") governs how something is done; on its own it is never a reason to remove a feature. Removing one needs an explicit instruction from the user, or `IDEA.md` / `SPEC.md` naming it as a non-goal
- When the form cannot change without losing the function, stop and record the conflict in `TODO.AI.md` and report it as a spec defect instead of choosing
- An existing test is never deleted, skipped or weakened to make a change pass; a removed or weakened test is a regression
- **Search and read before every change:** find the code, the tests and the spec rule the change touches (search the codebase and this file), read them, then change them; never write from memory or assumption; then inventory the WHOLE topic before the first edit: list its terms (the name, synonyms, file names and paths, numbers and limits, and the wording that states it such as "only", "all", "one", "never more than"), grep each across the project (code, tests, docs, config, i18n catalogs, templates, examples, directory trees, checklists, CI and Makefile steps, `.claude/rules/*.md`, `IDEA.md`, `TODO.AI.md`) and this file, read every hit in its section and classify it as change, keep (with the reason) or reference, change every place that states the rule, then grep again so that each remaining hit is a deliberate keep; state the inventory (terms, counts, places kept and why) in the report. Then verify every claim of the text you write against its owner: for each table, file, key, route, section, role, command or ordering the text names or relies on, grep its definition and confirm the property you assert (the store or file it lives in, who owns it, its type, which rows share a transaction, which step runs first, what happens on a crash between two steps), never assume that two things named in one sentence live together, and do not write a claim the definitions do not confirm; list each named entity with the line that confirms it. A change that edits only the place the task names while other places of the same topic remain is not finished

## ⚠️ CRITICAL: Spec-Driven and Test-Driven ⚠️

**Projects built on this spec are spec-driven and test-driven: the spec says how the project works, the tests prove it works that way, and the code is written to pass them.**

- Order of work: read the spec sections, make ALL the related changes together with the tests that assert what the spec says, then run the gate ONCE over the whole change set; never a test, build or lint run after each file or edit. A test asserts the new behavior, so it would fail on the old code
- A test asserts the behavior the spec defines, never whatever the code currently does; a test copied from the code's current output freezes its bugs in place
- When code and a test disagree, the spec decides: fix the code to match the spec; change a test only when the spec changed
- Every ordered sequence, checklist item and MUST/NEVER rule in this spec with observable behavior has a test that fails when it is violated. Example: the spec orders the reset check before the first screen reads the database; a start that reads first fails the test
- Details: "Spec-Driven Tests" in the testing PART

## Attribution

**AI operates on behalf of the user in a Senior Developer / UI-UX Designer capacity.**

## ⚠️ CRITICAL: AI.md is authoritative (except where SPEC.md overrides)

- `AI.md` is read-only during routine work
- `IDEA.md` is where project-specific values and product rules live
- Loader files (`CLAUDE.md`, `.claude/CLAUDE.md`) stay short and point back to `AI.md`
- `AGENTS.md` at the project root is a real-file copy of `CLAUDE.md`'s exact content, kept in sync whenever `CLAUDE.md` changes — never a symlink (not portable across all platforms/filesystems)
- If a loader file and `AI.md` disagree, `AI.md` wins
- `.claude/memory/` holds durable, project-specific knowledge discovered during
  development — decisions, gotchas, conventions unique to this codebase — distinct
  from `AI.md` (spec) and the loader files above. Committed to the repo, not
  gitignored. One markdown file per topic, YAML frontmatter (`name`, `description`,
  `type: project`), indexed by `.claude/memory/MEMORY.md`, read on demand. Same
  credential-masking rule as everywhere else. `~/.claude/**` (global) stays
  read-only, deployed only via `claudemgr/config`'s `install.sh`; `.claude/memory/`
  here is read/write in this repo directly

## ⚠️ CRITICAL: Specification Outranks Global Configuration ⚠️

**The project's spec files outrank every global, user-level or machine-level instruction.** The global files of an AI tool (`~/.claude/` with its `CLAUDE.md`, memory, settings, agents, skills and hooks, `~/.codex/`, `~/.agents/`, `~/.gemini/`, and any other user-level or machine-level instruction, memory, rule or agent definition a tool loads) are defaults for work that has no project specification. In a project with `AI.md`, global files never override the AI.md baseline or an explicit project-specific SPEC.md override. The SPEC.md override applies only within its stated scope; AI.md remains authoritative wherever SPEC.md is silent.

| Rule | Detail |
|------|--------|
| **Order of authority** | An explicit project-specific override in `SPEC.md`, then the `AI.md` baseline wherever that override is silent, then any global configuration. `IDEA.md` never overrides any of them |
| **Conflict** | When a global rule and the specification differ (commit format, comment style, directory naming, build method, tool choice, output style, anything), the specification wins, with no question to the user and no blending of the two |
| **Silence** | A global rule applies only where the specification says nothing about the subject. Once `AI.md` or `SPEC.md` defines it, the specification's answer is the whole answer |
| **Never loosens** | A global file never relaxes a requirement of the specification, never permits what the specification forbids and never turns a required step into an optional one. A global "ask first" or "never do X" does not cancel work the specification requires |
| **Remembered preferences** | A preference carried in a tool's memory, a cache or an earlier session ("last time we did it this way") is a global rule and follows the same order. It is re-checked at the moments listed in "Always Work From the Newest Spec Files" |
| **Not overridden** | The user's own instructions in the current conversation, and the confirmation a tool asks before a destructive action. Those come from the user, not from a global file |
| **Loaders** | A project's loader files (`CLAUDE.md`, `AGENTS.md` and any tool-specific equivalent) point to `AI.md` and carry at most the short critical-rules summary of this file's loader template; that summary repeats `AI.md`, never overrides, loosens or adds to it, and where the two differ `AI.md` wins and the loader is refreshed |
| **Reporting** | A global rule found to contradict the specification is not followed, and the global file is never edited from a project session. When the global rule is wrong for projects in general, say so to the user in one line |

## ⚠️ CRITICAL: Always Work From the Newest Spec Files

**`AI.md`, `IDEA.md` and `SPEC.md` (and `TODO.AI.md`, `TODO.md` and `PLAN.AI.md`) can change while a session is open:** the user edits them, a `git pull` or merge brings new versions, the template is copied over `AI.md`, another tool or session writes them. Whatever was read earlier in the session, or remembered after the context was compacted or cleared, is a cache and may be stale. The assistant never works from that cache without checking it. When the copy in memory and the file on disk disagree, the file on disk wins.

| Step | Rule |
|------|------|
| **Fingerprint when reading** | Every time one of these files (or a PART of it) is read, note its fingerprint: its size and modification time (`stat -c '%s %Y' {file}`) and, in a git repository, the last commit that touched it (`git log -1 --format=%h -- {file}`) |
| **Check before acting** | Compare the fingerprints, and run `git status --porcelain -- AI.md IDEA.md SPEC.md`, at each of these moments: before starting each new user request, before starting to implement a PART or a TODO item, after any `git pull`, checkout, merge or `git stash pop`, after the context is compacted or cleared, and before writing a commit message. This is a status check, not a re-read: it costs one short command |
| **Re-read only what changed** | A changed, new or missing file counts as changed (a newly created `SPEC.md` or `IDEA.md` can override what was assumed). Read the difference (`git diff` against the version that was read, or the headings that moved) and then only the affected PARTs or sections, never the whole file. A fingerprint that was never recorded counts as changed |
| **Say what changed** | State in one line which file changed and which part of the work in progress it affects, update the task list or plan to match, then continue. A change that contradicts work already done is fixed before more work is built on it |
| **The user never has to say a file changed** | The check above runs on its own at the listed moments. An edit to `AI.md`, `IDEA.md` or `SPEC.md` is picked up from the files on disk at the next check; the assistant never waits to be told, and never answers from what a file said earlier in the session |
| **Agents the assistant launches** | A subagent or fork works from the current files, not from a summary. Its prompt names the files and the PARTs or sections that apply (never rules paraphrased from memory) and says to read them from disk; the agent runs this same fingerprint check when it starts, and its start counts as "before starting each new user request". When the report comes back, the launching instance runs the check again before it uses the report, and an edit made while the agent worked is applied before the work continues |
| **If it cannot be checked** | When the files cannot be read or the fingerprint command fails, say so and do not guess from memory |
| **What this never allows** | Re-reading the whole specification after every edit, or editing `AI.md` in a project (it stays a read-only copy of the template): the check above is the only recurring cost |

## ⚠️ CRITICAL: Immutable Application Identity

`{app_id}` (`applicationId`) can NEVER change after first release — changing it publishes a different app, orphans every install, and breaks updates. For a shipped app, the value in `app/build.gradle` wins over the derived default and is frozen in IDEA.md.

## ⚠️ CRITICAL: No Host Toolchain

The Android SDK, Gradle, and JDK MUST NOT run on the host machine.

- Never invoke `sdkmanager`, `gradle`, `./gradlew`, `javac`, or lint tooling directly on the host
- Every build, test, and lint executes inside Docker using the selected project toolchain image (PART 4; the maintained `casjaysdev/android:latest` image by default)
- The host's role is limited to editing source files, version control, and orchestrating Docker
- If a contributor's environment cannot run Docker, they cannot build this project — that is intentional, not a bug

## ⚠️ CRITICAL: File Paths and Project Root

Project root is `{project_dir}`: the Git top-level from `git rev-parse --show-toplevel`; without Git metadata, the directory containing `AI.md`. All paths are project-relative unless stated otherwise. This template governs only this project's files and work. A path outside `{project_dir}` (for example, `../../myotherproject/repo` or `/usr/bin/myscript`) is not subject to this project's layout, naming, or validation rules; a mismatch there is not a defect in this project. Do not inspect or change an outside path just to make it match. Explicit external runtime or deployment paths remain part of the product contract, not project source files. AI must not move the project root or invent sibling repositories. **Never edit files outside the project root to work around a problem inside it** — no host system files (`/etc/*`, shell rc files, systemd units), no sibling/other repositories, no global tool configs, and never the host toolchain (see "No Host Toolchain" above). A failing build, missing dependency, or broken tool inside the project is fixed in the project's own code/config/Docker image, never by reaching outside it. The only exception is an external path the user explicitly names for that specific task.

## ⚠️ CRITICAL: Keep Documentation in Sync

Update these when their subject changes:
- `IDEA.md` when features or variables change
- `README.md` when install, usage, or packaging changes
- `CHANGELOG.md` (and the in-app what's-new asset if present) in the same commit as any user-visible change
- `LICENSE.md` when dependencies or attribution changes
- `metadata/` (F-Droid) when releases or store descriptions change

## Identity

| Item | Value |
|------|-------|
| App ID | `{app_id}` — immutable after first release |
| License | Source MIT, APK and AAB GPL-3.0-or-later ("Licensing & Attribution") |
| Language | Kotlin (official code style) |
| UI toolkit | `{ui_toolkit}` — **compose** (default for new apps) or **views** (existing apps keep theirs); never mix per screen without an IDEA.md migration plan |
| Min SDK | `{min_sdk}` — default **24** (documented community default); existing apps keep their shipped value; Wear/TV form factors may differ (PART 7) |
| Target / Compile SDK | Current stable at bootstrap; record in IDEA.md; keep target within store requirements |
| JVM target | 17 |
| Store targets | `{store_targets}` — default **fdroid + provider releases** (GitHub/GitLab/Gitea/Forgejo releases per git remote); **Play is opt-in** via IDEA.md (PART 13) |
| Module layout | Single `app/` Gradle module unless IDEA.md declares otherwise (Wear/TV companions get their own module) |

## Kotlin Style & Idioms

- **Style & lint**: `ktlint` (official Kotlin code style) formats every file; `detekt` runs in `make check` for static analysis (complexity, unused code, magic numbers) — both gate every commit, the Kotlin equivalent of `go-lint`/`rust-lint` for this project.
- **Null safety**: `!!` is forbidden outside test code — use safe calls (`?.`), the elvis operator (`?:`), or `requireNotNull()`/`checkNotNull()` with a message. Platform types from Java interop are wrapped/annotated at the boundary, never leaked raw into app code.
- **Immutability first**: `val` over `var`; data classes carry no `var` properties unless the object is genuinely mutable state; expose read-only `List`/`Map`/`Set` outside the owning scope, keep `Mutable*` variants private to it.
- **Structured concurrency**: never `GlobalScope.launch` — every coroutine is scoped to `viewModelScope`, `lifecycleScope`, or an explicit `CoroutineScope` tied to a component's lifecycle and cancelled with it. Long-running background work uses `WorkManager` (PART 8), never a detached coroutine.
- **State modeling**: `sealed class`/`sealed interface` for UI/domain state (`Loading`/`Success`/`Error`, not a nullable value plus a boolean flag) — `when` over a sealed hierarchy stays exhaustive; no `else` branch that would silently swallow a future new case.
- **Visibility**: `private`/`internal` by default; a member is `public` only when it is genuinely part of the module's external API.
- **Scope functions**: `let`/`run`/`with`/`apply`/`also` used for their idiomatic purpose (null-check unwrap, object configuration, side effects) — never chained more than two deep, and never used to smuggle multi-statement logic into what reads like a one-liner.
- **Naming**: standard Kotlin conventions — `UpperCamelCase` types, `lowerCamelCase` members/functions, `SCREAMING_SNAKE_CASE` top-level/companion `const val`s; no Hungarian notation, no `m`/`s` prefixes.

## Boolean Handling

**Every boolean is read through one helper pair (`String.isTruthy()` and `String.isFalsey()`), case-insensitive and trimmed.**

| Truthy | Falsey |
|--------|--------|
| `1`, `y`, `t`, `yes`, `true`, `on`, `ok`, `okay`, `enable`, `enabled`, `yep`, `yup`, `yeah`, `ja`, `aye`, `si`, `oui`, `da`, `hai`, `affirmative`, `accept`, `allow`, `grant`, `agree`, `approve`, `confirm`, `permit`, `include`, `active`, `sure`, `totally`, `always` | `0`, `n`, `f`, `no`, `false`, `off`, `disable`, `disabled`, `nope`, `nah`, `nay`, `nee`, `nix`, `nein`, `non`, `niet`, `iie`, `lie`, `negative`, `reject`, `block`, `revoke`, `deny`, `disagree`, `decline`, `cancel`, `forbid`, `exclude`, `inactive`, `noway`, `never`, `none` |

- Empty or unset uses the default. An unrecognized configuration value is warned once and ignored; unrecognized input from a user is an error.
- **Never hardcode a boolean:** every boolean that is read (configuration, environment, flag, form field, cookie, query, prompt reply) goes through these truthy/falsey words; never compare it with a literal `yes`, `no`, `1`, `0`, `true`, `false` or `on`.
- **`ask` is neither truthy nor falsey:** it means ask the user. A setting that offers `ask` beside the boolean words prompts, and the reply is parsed with these words; an empty reply takes the prompt's default and any other unrecognized reply asks again. Where nobody can be asked (no TTY, a service, a non-interactive run) the prompt's default applies. On a setting that does not offer it, `ask` is an invalid value.

## ALWAYS DO

- **ALWAYS resolve placeholders from `IDEA.md ## Project variables`** — `AI.md` is read-only; never edit placeholders in place
- **ALWAYS load PARTs by slice** — `grep -n "^# PART N" AI.md`, read only that slice; cross-refs inside a slice: finish the slice first, then follow
- **ALWAYS check the IDEA.md `### Applicability` matrix before applying a conditional PART** (5 database, 8 notifications/services/background/media, 9 network, 10 backup/sync) — an app that doesn't use the capability skips the conditional part of the PART (for PART 5 only the Room/database sections: its Preferences and Files sections apply to every app)
- **ALWAYS treat `{app_id}` as immutable** — never change `applicationId` in an app that has shipped (a fork is a different app: it resets `{app_id}` at first setup)
- **ALWAYS build inside Docker** using the selected project toolchain image (PART 4; `casjaysdev/android:latest` by default) — never install the Android SDK, Gradle, or a JDK on the host
- **ALWAYS follow "Schema changes" for any Room schema change** (PART 5): additive migration or a moved reset cutoff, never destructive-migrate
- **ALWAYS keep credentials out of the database** — Android Keystore–backed storage only (PART 6)
- **ALWAYS keep `minSdk` working** — new dependencies must respect the project's `minSdk` or be guarded by `Build.VERSION.SDK_INT` checks
- **ALWAYS keep the F-Droid flavor reproducible** (PART 13) — no non-deterministic codegen, no proprietary services, no network-fetching Gradle plugins
- **ALWAYS use `Flow`/`StateFlow` for new reactive code** — never introduce LiveData, RxJava, or callback chains
- **ALWAYS run `make check` before every commit** — compile + `ktlint`/`detekt` lint + JVM unit tests; never commit with errors, violations, or failing unit tests
- **ALWAYS follow the commit workflow** in PART 1 — `gitcommit --dir {dir} all` is the only commit path
- **ALWAYS use available internet access to research uncertain or changing external and technical facts** in current authoritative documentation, project sites, standards/RFCs, release notes, security advisories/CVEs, and other sources needed to verify them; ask only when a project-specific behavior choice remains undefined after checking AI.md, IDEA.md, and authoritative sources
- **ALWAYS update `CHANGELOG.md` in the same commit** as any user-visible behavior change

## NEVER DO

- **NEVER add `TODO`/`FIXME`/`HACK` or commented-out code** to committed files
- **NEVER write inline comments** — comments go above the code, single line, ≤180 chars. Two exceptions only: tool-required same-line directives (`@Suppress`, `// noinspection`), and CI workflow SHA-pin version annotations (`uses: owner/action@{40-char-sha}  # vX.Y.Z`), which Renovate reads and rewrites in place and must never be moved above the `uses:` line
- **NEVER put comments in pure data formats** — no comments in `.json` (including `google-services.json`-style configs), `.env`/`KEY=VALUE` files, or CSV/TSV; document those in markdown instead. Gradle/Kotlin/XML/YAML take comments normally, above the line
- **NEVER commit secrets** — no keystores of any kind, no tokens, no API keys; a dev `keystore.jks` is permitted only as a locally generated, gitignored, never-committed artifact documented as dev-only
- **NEVER pull in Google Play Services** unless IDEA.md explicitly requires it — prefer pure-JVM/AOSP alternatives (e.g. ZXing over ML Kit). This is a design goal, not a checkbox: no-Play-Services plus F-Droid compliance (PART 13) together mean the app installs and fully functions on **any and all ROMs** — stock, de-Googled (GrapheneOS, CalyxOS, /e/, LineageOS without microG), and vendor forks alike — with zero feature loss and no silent GMS fallback. Every carve-out and API choice elsewhere in this spec is held to that same bar: plain AOSP/Android SDK APIs only, never something that degrades or breaks on a ROM without GMS installed.
- **NEVER create a `docker/Dockerfile.build` by default** — `casjaysdev/android:latest` covers virtually every need; escape hatch in PART 4
- **NEVER volume-mount over `/opt/android-sdk`** in the build container — it overlays the baked SDK
- **NEVER reimplement what a chosen library owns** — compose existing libraries; don't fork the wheel
- **NEVER add AI attribution** — no `Co-Authored-By:` or "Generated with" trailers anywhere

## Non-negotiables

1. **`applicationId` never changes** after first release (see ⚠️ CRITICAL above).
2. **No migrations yet** (PART 5 → "No Migrations"): a Room schema change only adds, with a numbered additive migration, or moves the reset cutoff; nothing converts old data, and only the `SPEC.md`-gated reset deletes it.
3. **Credentials never touch the database.** DB password columns, where a schema has one, are always empty strings. Storage: Android Keystore AES-GCM (PART 6).
4. **All builds run in Docker** (PART 4). The host has no SDK, no Gradle, no JDK. Never `sdkmanager`/`gradle` on the host.
5. **First run works with zero config.** No mandatory sign-in, no required server, no feature gating. Telemetry is opt-in only — default OFF.
6. **Dark mode is the default**; support dark/light/auto. Never hardcode colors — Material theme attributes and a central theme definition only.
7. **Threading discipline:** `lifecycleScope.launch {}` defaults to `Dispatchers.Main` — never call Keystore, database, or filesystem ops in a bare launch. Room suspend DAOs switch dispatchers automatically; direct Keystore/cipher calls do not — wrap in `withContext(Dispatchers.IO)`. Guard `withContext(Dispatchers.Main)` blocks in fragments with `if (!isAdded) return@withContext`.
8. **Activity composition over inheritance.** New screens are composables hosted by the single activity's `NavHost` (`ui_toolkit: compose`) or fragments hosted by container activities (`ui_toolkit: views`) — never subclasses of existing screens.
9. **Reuse existing notification channels** (PART 8) — never create a channel for a one-off event.
10. **Every text file ends with a single trailing newline.** Indentation: 4 spaces for Kotlin/Gradle (ecosystem standard), 2 for XML/YAML/JSON.
11. **Scripts, Makefile recipes and CI steps follow the shared stream and exit-code rules:** every error, warning and usage message goes to stderr (`>&2`), requested output to stdout, and every non-zero exit has a one-line reason on stderr. Exit codes: `0` success, `1` general error, `2` usage, `65` bad input, `66` not found, `69` a required tool, device or emulator is unavailable, `75` temporary failure, `77` permission denied, `78` invalid configuration (sysexits.h for `65`-`78`; `126`, `127` and `128+n` belong to the shell). The app's own error surfaces (PART 2) are UI, not streams.

## Device access reality

**AI/adb never has access to the user's physical device** — the development device, when one exists, is typically remote or absent. **Assume adb/USB is unavailable**: use an AVD (PART 11) where the system supports it, or treat the build artifact (APK) as the deliverable. Never block a task waiting for a physical device.

## Licensing & Attribution

- `LICENSE.md` has three parts: `# 1. Source Code` (this repository's own files, MIT), `# 2. Built Binaries` (every APK and AAB, GPL-3.0-or-later, with the GPL-3.0 text and the release tag as the source) and `# 3. Attributions` (third-party code and content, each under its own license).
- Dependency licenses: MIT, BSD-2/3-Clause, Apache-2.0, ISC, MPL-2.0, Zlib, LGPL, GPL-2.0-or-later and GPL-3.0 are allowed with attribution; AGPL-3.0 only when IDEA.md names it; GPL-2.0-only, source-available and unknown licenses are denied. A proprietary SDK cannot be part of a GPL APK.
- Third-party licenses: list every bundled dependency and content license in the app's About/Licenses screen (Gradle license-report plugin or a maintained static `NOTICE` section). Attribution does not itself grant permission; check the exact license and integration. Separate independent works may retain their own licenses when redistribution is permitted and all conditions are met.
- Bundled assets (fonts, icons, sounds) must have terms that permit the exact redistribution; they may remain separately licensed. Record source, version, license, required notices, and modifications per asset in IDEA.md and the user-visible notices.
- **Provenance applies to licensed works, not to data.** A licensed work is something distributed under its own license or terms that the project ships: a font, an icon set, an image, sound or video asset, a GeoIP-style database, a published dataset or corpus, a third-party translation catalogue, or code. Only a licensed work has provenance to document. Everything else is used as given (`src/data/**`, test fixtures, sample data and any content the owner supplies, copied or exported from web pages included): no provenance record, license or permission check, ownership question or `source` key, ever. The owner supplying it is the authorization, and the AI never asks about it. Each licensed work needs documented provenance BEFORE it is embedded: exact source, version and retrieval date; the license and terms permitting the exact copying and redistribution; required notices and attribution; and item-level license metadata. Independent content may remain under its own license and be distributed alongside the app when it remains separate and all conditions are met; do not label it MIT merely because the app is MIT. Content with no stated license, a license that forbids redistribution or an unknown origin is not bundled; ask the user instead of guessing. Strings the project translates itself (AI or human, through the localization process) are its own work and need no source record; a translation copied from another project, a service or a third-party catalogue is third-party content and follows this rule.
- Free & open source: no paid tiers, no feature gating, no activation gates, no telemetry-based licensing enforcement.

## Reading discipline

This file cannot be fully read in one pass and must not be. Navigate with the PART Index, load the single PART the task needs, and follow cross-references only after finishing the slice you set out to read.

## Precedence

1. `SPEC.md` — project-specific rule overrides (highest; only where it exists)
2. `AI.md` (this file) — architecture and engineering rules; wins any conflict with IDEA.md (fix IDEA.md)
3. `IDEA.md` — project variables and business decisions; fills in what AI.md deliberately leaves open
4. `CLAUDE.md` (project) — short loader only; never spec content
5. Global `~/.claude/` rules — apply where this file is silent

---

# PART 1: PROJECT FILES & GOVERNANCE

## Repository Rename

**When the user says to rename the project or repository, or to move it to another organization, the AI changes everything in the files and on the remote, and never moves or renames the local directory.** Moving a directory out from under a running session or process breaks it, so only the user does that.

- **Change:** every reference the naming rules of this file say a rename changes, the remote repository's name or owner, the `origin` URL, and the repository description, website and topics
- **Record:** add an item to `TODO.AI.md` with the old and new organization and name, the current directory, the directory expected by the path pattern, and the `mv` command for the user
- **While the directory is still old:** the new names are current. Take them from `IDEA.md` and the `origin` URL, never from the directory name, and never change a new name back to match the directory
- **After the user moves it:** when the directory matches the recorded path, remove the item; the old names are history

## Repository Metadata

**The AI keeps the remote repository's description, website and topics true; the user never does this by hand. This is standing permission to edit these three fields without asking.**

| Field | Value |
|-------|-------|
| **Description** | One plain line saying what the project is and does, taken from `IDEA.md`. A placeholder (`repo for …`, the bare name) or an empty value is always replaced |
| **Website** | The official site, else the published documentation site (ReadTheDocs, then Pages), else empty; never guessed or derived from the name |
| **Topics** | A few lowercase tags: language, project type and main features |

- **When:** after the first push, whenever the source of a value changes, and whenever a placeholder or stale value is noticed
- **How:** the provider's CLI or API (GitHub: `gh repo edit` with `--description`, `--homepage`, `--add-topic`; `glab` and `tea` or their APIs elsewhere)
- **Visibility:** the AI never changes it unless the user specifically says so ("make the repo public", or similar wording)
- **Never:** change the name (except on a rename the user asks for, "Repository Rename"), default branch or any other setting; edit a repository the user does not own (forks and external contributions); put private or secret information in a value
- A provider that cannot be reached or refuses is reported, and does not block the work

## Project Files

| File | Purpose | Update When |
|------|---------|-------------|
| **AI.md** | Implementation spec (HOW) - authoritative baseline, read-only | No — use SPEC.md for explicit project-specific rule overrides |
| **SPEC.md** | Project-specific rule overrides (optional, may be empty) | When a project rule must contradict this specification or global |
| **IDEA.md** | Project plan (WHAT) | Features or variables change |
| **TODO.AI.md** | Task tracking (AI-owned) | Tasks added/completed |
| **TODO.md** | Task tracking (human-owned) | AI may mark done; never delete/empty |
| **PLAN.AI.md** | Implementation plan (AI-owned) | Planning new work |
| **PLAN.md** | Implementation plan (human-owned) | AI may mark done; never rewrite wholesale |
| **PROMPT.md** | Prompt/instructions (human-owned) | AI reads and follows it; never rewrite or delete |
| **README.md** | User-facing install/usage docs | Usage changes |
| **LICENSE.md** | Project + dependency licenses | Dependency set changes |
| **CHANGELOG.md** | Keep-a-Changelog format; release-notes source (PART 13) | Every user-visible change, same commit |
| **release.txt** | Optional local-build version, read only by the Makefile (PART 13 → Versioning); empty or missing = devel rule | Local-build version changes |

## Mandatory Compliance Schedule

| When | Action | Purpose |
|------|--------|---------|
| Before each task | Read only the spec parts relevant to what you are about to implement — do not pre-load speculatively | Prevent token waste |
| Every 3-5 changes | Stop and verify against spec | Catch drift early |
| Before task completion | Full compliance check | Ensure correctness |
| When uncertain about a spec requirement | Read that specific section — never guess, never rely on prior-session memory | Accuracy without waste |

## Self-Validation Loop

**AI MUST verify its own work with real tools before reporting a task as done. Do not rely on "the code looks right."**

**This rule applies to EVERY change type covered by this specification — Kotlin logic, UI, storage, services, build, Docker, CI/CD, configuration, documentation, security — not only one category.** Whatever you touched, you verify.

Getting code correct on the first try is much harder than iterating with feedback. Close the loop every time. All execution goes through the project's containerised targets — never a host SDK/Gradle/JDK.

| Change type | How to verify |
|-------------|---------------|
| Kotlin / library logic | Run `make check` (JVM unit tests) inside the container, and `make test` as well when an emulator/device is reachable; compare output against expected |
| Behavior-preserving refactor | Diff outputs of old vs. new path on representative inputs (don't trust that the diff "looks right") |
| UI change | Build, run on an emulator (PART 11), capture a screenshot; compare against the canonical flow in IDEA.md |
| Room schema change | Run the schema test (`MigrationTestHelper` against committed schemas for each additive step, a JVM test that `make check` runs); never ship an untested step |
| Bug fix | Reproduce the bug FIRST so you have a failing signal, then verify the fix makes it disappear; add a regression test where feasible |
| Configuration / preferences | Exercise defaults on first run; verify validation rejects bad input with a useful error |
| Build / Gradle / Docker change | `make check` + `make build`; confirm APKs land under `$PROJECT_TMP_DIR/android/build/` |
| Temp/cache layout | Confirm one stable `${TMPDIR:-$HOME/.local/tmp}/{project_org}/{internal_name}/` root, one reused Gradle cache, build outputs under `android/build/`, and run data removed after use |
| CI/CD workflow | `act --list -W {file}` passes; run on a branch where possible; verify each job's exit status, not just YAML validity |
| Security-sensitive change (crypto, Keystore, input validation, exported components) | Test both the success path AND attempted bypass paths; never assume a guard works without exercising it |
| Documentation / README | Render markdown; verify links, code samples, and example commands actually work |

**Iteration rules:**
- Checks run once, after all related changes are made, never after each file or edit
- A failed check is data, not failure — fix everything it reported, then run it again until green
- Never report "done" while any verification is still red
- If a check reveals the change is wrong in a way that can't be patched, revert and re-plan; do not paper over a failing check
- When verification is genuinely impossible in this environment (no emulator, no device, no network): say so explicitly. List what was checked and what could not be, so the user knows where to look

**Reference:** based on published guidance about AI coding agent self-validation (Eivind Kjosbakken, Towards Data Science, 2026) — when an AI agent is given verification tools (output diffing, emulators, test runners) and allowed to iterate, one-shot success rate, run length, and task complexity all improve substantially.

## Loader Files

| Tool | Primary Loader | Alternate Loader | Personal Override |
|------|----------------|------------------|------------------|
| Claude Code | `CLAUDE.md` | `.claude/CLAUDE.md` | `CLAUDE.local.md` |
| Other agents (Codex, Copilot, etc.) | `AGENTS.md` | - | - |

**Loader rule:** loader files stay short. Long-form product content belongs in `IDEA.md`; long-form implementation policy belongs in `AI.md`. A loader and any `ai-rules.md` carry the topic-inventory rule of "Search and read before every change" as one line: before the first edit, grep every term, file name, number and limit of the topic across the project and change every place that states it. A loader is at most 150 lines and 16 KiB (hard ceiling 200 lines; `AGENTS.md` is the same text and Codex reads it under a 32 KiB combined cap) and each rule file at most 200 lines. `AGENTS.md` is always generated/reconciled as an exact real-file copy of root `CLAUDE.md` — never a symlink (not portable across all platforms/filesystems).

## Build commands

| Goal | Command |
|------|---------|
| Compile + lint + JVM unit-test gate | `make check` |
| Debug APKs → `$PROJECT_TMP_DIR/android/build/` | `make build` |
| Release APKs → `$PROJECT_TMP_DIR/android/build/` (local verification only) | `make release` |
| `check` plus instrumented/UI tests when an emulator/device is reachable | `make test` |
| Install universal APK to device | `make install` |
| Clean | `make clean` |

`make release` builds release APKs locally for verification only — production releases are still published by the channel workflows (PART 12/13), never from a local `make release` run.

## Code editing rules

1. **Comments above, never inline**; single line, ≤180 chars; no TODO/FIXME/HACK; no commented-out code.
2. **Don't reimplement what's there** — compose the chosen libraries.
3. **Schema change → "Schema changes"** (PART 5), same commit.
4. **Crypto stays at the boundary** — the single Keystore-backed store (PART 6); never ad-hoc crypto or credential storage.
5. **Threading discipline** per PART 0 → Non-negotiables rule 7.
6. **Sync surface is opinionated** — new persisted entities update collector/applier/matrix (PART 10) or document the exclusion.
7. **Keep `minSdk` working**; guard newer APIs with `Build.VERSION.SDK_INT`.
8. **F-Droid flavor stays reproducible** (PART 13).
9. **`Flow`/`StateFlow` only** for new reactive code.
10. **AI.md is architecture, CLAUDE.md is a loader** — architecture changes update AI.md/IDEA.md; never add spec content to CLAUDE.md. `AGENTS.md` mirrors `CLAUDE.md` exactly (real file copy, never a symlink).

## Commit workflow (required on every commit)

1. `git status --porcelain` + `git diff --stat` — see exactly what changed.
2. **Run `make check`** — compile + `ktlint`/`detekt` lint (PART 0 → Kotlin Style & Idioms) + device-free JVM unit tests; the mandatory pre-commit gate (instrumented tests need a device/emulator the build host generally lacks — that is why the gate is `check`, not `test`). Run `make test` when an emulator/device is reachable and the change touches security-critical code (crypto, storage, transport, exported components) — and always before tagging a release. Never commit with a failing check or a new lint violation.
3. **Changelog gate** — user-visible change ⇒ `CHANGELOG.md` (and the in-app what's-new asset if present) staged in the same commit.
4. Write `{dir}/.git/COMMIT_MESS` from that output — every changed or untracked file needs a `- path: change` bullet (a `- dir/: …` bullet covers the files beneath it); never from memory.
5. **Doc-sync line** — for whichever of `IDEA.md` / `README.md` exists at the project root, add `- IDEA.md: updated (<what changed in Business Logic>)` or `- IDEA.md: N/A — no user-facing change` (the same for `README.md`); only Business Logic changes count as "updated".
6. Re-read `COMMIT_MESS` against the diff; rewrite if anything is missing or wrong.
7. `gitcommit --dir {dir} all` — the only commit path; never bare `git commit` or `git push` (they bypass signing and the unified commit+push wrapper), never `-m`/`--message`. Call it as plain `gitcommit` with no path prefix and never read its script. `gitcommit --dir {dir} spec` commits only markdown spec files.

**Format:** `{emoji} {Verb} {specific subject} {emoji}`, at most 64 characters INCLUDING the two emojis, + blank line + body + `- path: change` bullets. Emoji map: ✨ feat · 🐛 fix · 📝 docs · 🎨 style · ♻️ refactor · ⚡ perf · ✅ test · 🔧 chore · 🔒 security · 🗑️ remove · 🚀 deploy · 📦 deps. No bare `@` handles (they notify and link a GitHub user); no AI attribution trailers; never invent a role label such as "operator decision" for who made a change — state the fact plainly ("removed at the user's request") or leave the attribution out.

**Scope:** a commit's scope is the resolved unit of work, not "one fix" by default — decide the scope BEFORE fixing, in this order (first match wins): **(1)** user states or implies a single commit → everything for that request in one commit, overriding every rule below (never the gates); **(2)** ad hoc "fix X and anything else you find" → one commit for the whole request; **(3)** multi-file bug fixes → one commit per group of files actually coupled by dependency/root cause, split when files are independent; **(4)** findings-based work (audits, reviews, numbered fix-lists) → one commit per finding by default, batched only when genuinely inseparable; **(5)** feature work → one commit for the entire feature plus directly-related bugs, never split per part. Never commit a half-finished or inconsistent state. Unrelated bugs found mid-feature go to `TODO.AI.md`, except app-breaking bugs, which must be fixed immediately.

**Findings-based work:** before writing `COMMIT_MESS`, re-list every finding by its original number and confirm with a grep or diff that its fix is present in the working tree. A finding without a matching diff hunk is not fixed: do not list it as done, and either resolve it or say plainly that it is deferred.

**Host execution (NEVER):** the project's own binary or app never runs on the host machine, not even for `--help`, `--version` or any other flag, and neither do its build and test toolchains. Everything runs in a container or a VM: builds and tests in the toolchain image, a desktop binary in a container with a virtual display (for example Xvfb) or in an Incus VM, an Android app in the emulator. The only commands run on the host are orchestration (`make`, `docker`, `incus`, `git`). A person installing the finished product on their own machine is the product's own install path, never AI or development work.

**Host files are never written, replaced or deleted (NON-NEGOTIABLE).** No AI action, script, test or build step creates, overwrites, moves or deletes a file under a system path: `/usr`, `/bin`, `/sbin`, `/lib`, `/lib64`, `/etc`, `/var`, `/opt` or `/boot` (on current systems `/bin`, `/sbin` and `/lib` are symlinks into `/usr`, so a write to `/bin/x` replaces `/usr/bin/x`). Outside the project directory and the project temp tree (`${TMPDIR:-$HOME/.local/tmp}/{project_org}/{internal_name}/`) nothing is written unless the task names that path; the product's own install on a person's machine is its install path, never AI or development work. A test that needs a fake command (`uname`, `curl`, `git`, a mock server) writes it ONLY into a directory it created with `mktemp -d` under the project temp tree, puts that directory first on `PATH` for the child process alone, and removes it on exit. Every such script starts with `set -u` and checks the directory before its first write: it is non-empty, it is an existing directory, and its resolved path (`realpath`) lies under the project temp tree, never `/`, `/usr`, `/bin` or `/etc`; a failed check aborts before any write. A system file reported as modified (`rpm -V`, `dpkg -V`) is reported to the user at once and never repaired silently.

**Definition of done:** a unit of work is done only when it is committed and pushed, never when files are merely edited. In a project directory with no Git metadata (no `.git`), nothing can be committed or pushed: the work is done when the same review, gates and `TODO.AI.md` update pass, and the report says nothing was committed because the directory is not a Git checkout. No git command, `git init` included, is run there. The main instance (an instance started as an agent included) reviews the full diff, runs all project-defined local test and lint/quality gates for every unit of work before any commit, regardless of task type or files changed (CI filters and `[skip ci]` only affect provider workflows and never waive local gates), makes `TODO.AI.md` true, writes and re-reads `COMMIT_MESS`, runs `gitcommit` after the branch gate passes, and checks that the push succeeded and, if CI ran, that it is green (a filtered or skipped workflow never replaces the local gates). A subagent's report is a hand-back: the main instance runs these steps right after it, without waiting for the user. It stops earlier ONLY for a failed branch gate, a gate or hook it cannot fix (reported with the check, its output and what was tried; a hook block is never bypassed automatically), a decision only the user can make (one specific question), an explicit wait or approval rule, or a destructive action needing confirmation, and it names the reason. It never ends at "edits finished" or with a message telling the user to commit.

**Definition of done:** A project built from this template is incomplete until every applicable requirement in this AI.md is implemented, every specified test and validation gate passes, and every applicable final checklist item is complete. A failed test or gate blocks commit. Never delete, skip, weaken, or bypass a test or gate just to make it pass; fix the implementation or a demonstrated defect in the test/spec while preserving the intended coverage. Commit only after all required checks and checklist items pass.

**Who commits:** only the main session runs `gitcommit` or writes `COMMIT_MESS`. Agents and subagents never commit or push, never write `COMMIT_MESS`, and never run `make`, tests, lint or any gate — they edit their scoped files and report back; the main session reviews the full diff, runs the gates once and commits.

**Push behavior:** push is immediate and irreversible, and `gitcommit` creates the remote repository when it does not exist yet. To skip pushing, `touch .no_push` (confirm with the user first). If the push fails offline, run `gitcommit --dir {dir} push` later — do not recreate `COMMIT_MESS`.

**Hook blocks and overrides:** a hook that blocks a commit (test/lint gate, doc-sync, `COMMIT_MESS` coverage) is reported to the user and never bypassed automatically. The `TEST_LINT_GATE_OVERRIDE=1` and `DOC_SYNC_GATE_OVERRIDE=1` prefixes exist only for a user who explicitly directs the bypass after confirming the underlying check passed.

**`TODO.AI.md` completion:** a committed TODO file must be true at the moment of the commit. (1) Implement the task; (2) delete its item from `TODO.AI.md` in that same change, before `COMMIT_MESS` is written, so the commit never leaves finished work listed; (3) run `gitcommit`, and if it fails put the item back and fix the cause (an item never disappears while its work is uncommitted or failing); (4) a partly done item is rewritten to the remaining work, never left unchanged; (5) before every commit re-read `TODO.AI.md`, `TODO.md` and `PLAN.AI.md` and confirm nothing this commit completes is still open and nothing is listed done that is not implemented; (6) the commit that deletes the LAST item is titled for the work it completes like any other commit, never `all todo items have been completed` or any other status line; the title is `{emoji} {Verb} {specific subject} {emoji}` (at most 64 characters including the two emojis) that a reader of `git log --oneline` understands without the TODO file, and each body bullet is a specific `- path: change` line, never `Task 1 completed`. The human-owned `TODO.md` is never emptied or truncated by AI — only individual items are marked done in place.

## Terminology

Maintain a terminology table in IDEA.md for the app's domain nouns (what a "session", "tab", "profile", etc. mean in THIS app) and use those terms consistently in code, comments, commits, and bug reports — never substitute synonyms.

---

# PART 2: ANDROID APPLICATION MODEL

This specification targets a **single Kotlin Android application**: one `app/` module by default, form factors per IDEA.md (PART 7), zero-config first run, and no hosted services — the app may consume remote services but never hosts any.

## Application class

A single `Application` subclass at the package root: initializes logging, theme manager, notification channels, and any DB/preference singletons. Keep `onCreate()` fast — defer heavy work to lazy init or WorkManager.

## Screens

Screen architecture follows `{ui_toolkit}`:

**compose (default for new apps):**
- Single-activity; screens are composables in a `NavHost`, typed routes (kotlinx-serialization route objects, not string-building).
- State: `StateFlow` from view-models collected with `collectAsStateWithLifecycle()`; composables are stateless — state hoisted, events up.
- Theming via `MaterialTheme` (PART 7); no view-based `PreferenceFragmentCompat` — settings are composable screens backed by the same preference wrapper (PART 5).

**views (existing apps):**
- Activities for top-level destinations; fragments for settings pages and embedded panels.
- Settings use `PreferenceFragmentCompat` with one XML per category under `res/xml/`, hosted by a single `SettingsActivity` container; from `expanded` the category list and the page are two panes ("Views toolkit equivalents").
- Navigation: explicit intents with typed extras (`EXTRA_*` constants); never implicit intents for internal navigation.
- State: `StateFlow` exposed from managers/view-models, collected with `repeatOnLifecycle(Lifecycle.State.STARTED)`.

Both: never mix toolkits within a screen; a views→compose migration is incremental (one screen per commit) and declared in IDEA.md.

## Dependency injection

- Default: **manual DI** — constructor injection with an application-scoped container on the `Application` subclass; view-models via a factory.
- Koin is an acceptable IDEA.md opt-in for larger graphs.
- Hilt only if IDEA.md explicitly declares it (heavier Google/KSP tooling; complicates F-Droid reproducibility checks).
- Whatever the choice: no service locators sprinkled in code, no static singletons holding `Context` (use the application context inside the container only).

## Runtime permissions

- Request **in context** — at the moment the feature needs it, never at app start.
- Show rationale UI (`shouldShowRequestPermissionRationale`) before re-asking; after permanent denial, offer a settings deep link — never loop the prompt.
- Every feature has a **graceful denial path**: the app stays usable, the dependent feature is disabled with a clear message.
- Every permission in the manifest is justified in IDEA.md; remove permissions when the feature is removed. Never request a broad permission when a narrow API exists (SAF over storage, photo picker over `READ_MEDIA_*`).
- **File-manager-class exception:** when the app's *core, declared feature* is unrestricted filesystem access — a file manager, a local SFTP/FTP/WebDAV server or browser, a sync client, a backup tool — SAF is not a narrower API, it is the wrong tool: it forces a per-tree user grant, hides `Android/data`/`Android/obb`, and blocks arbitrary path navigation, system-wide search, and cross-tree move/copy that the feature requires. For that class of app, `MANAGE_EXTERNAL_STORAGE` is the correct, narrowest-available API for the stated feature, not a broad-permission shortcut around one — request it lazily (only when the file-manager-class feature is opened, not at app start), with a rationale screen before the `ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION` settings intent, exactly like any other runtime permission above. Below API 30, fall back to legacy `READ_EXTERNAL_STORAGE`/`WRITE_EXTERNAL_STORAGE` + `requestLegacyExternalStorage`, since `MANAGE_EXTERNAL_STORAGE` doesn't exist pre-Android 11. This permission depends on nothing from Play Services — it's a plain AOSP/Settings-app grant — so it carries no conflict with the no-Play-Services rule and no F-Droid anti-feature (Google's own Play policy separately carves out "file manager whose core function is broad file access" as a named legitimate use, which is informative precedent, not the compliance gate here). Still complement it with SAF for cross-app "share/open with" flows, since other apps' pickers expect SAF URIs, not raw paths.
- **Default-app-role exception:** apps requesting a system default-app role (dialer, SMS, browser, assistant, home/launcher) via `RoleManager.createRequestRoleIntent(ROLE_*)` use a different grant mechanism than the dialog-based flow above — a one-time system role picker, after which holding the role auto-grants the permissions it implies (e.g. `ROLE_DIALER` implies call-log/phone-state access) with no separate per-permission prompt. The mechanism differs; the discipline doesn't — show an in-app rationale before launching the role-request intent, and keep the app usable with the role's feature disabled if the user declines. Plain AOSP `RoleManager` API, no Play Services tie, no F-Droid anti-feature.
- **Accessibility-service-class exception:** apps whose core, declared feature depends on `BIND_ACCESSIBILITY_SERVICE` (screen readers, gesture/automation tools, remote-assist apps) request it via a Settings deep link (`ACTION_ACCESSIBILITY_SETTINGS`), not a runtime dialog — the same rationale-before-ask discipline still applies. Declare only the capability flags the feature actually uses (`canRetrieveWindowContent`, `canPerformGestures`, `canRequestFilterKeyEvents`, etc.), each justified in IDEA.md same as any permission — an unused flag here is a bigger liability than an unused runtime permission, since it widens what the service can observe/control system-wide, not just what one feature can do. Plain AOSP API, no Play Services tie, no F-Droid anti-feature.
- **Launcher-class exception:** apps whose core, declared feature is replacing the home screen (`CATEGORY_HOME`) need `QUERY_ALL_PACKAGES` to enumerate installed apps for the app grid/drawer — `PackageManager` queries are otherwise scoped to declared `<queries>` elements since API 30, which can't express "every launchable app on the device." Prefer a declared `<queries>` block targeting `ACTION_MAIN`/`CATEGORY_LAUNCHER` first; fall back to `QUERY_ALL_PACKAGES` only when the feature genuinely needs visibility beyond launchable apps (e.g. listing non-launchable installed packages too), and justify it in IDEA.md as the launcher-class exception. No Play Services tie, no F-Droid anti-feature (Play separately requires a declared-use form — informative, not the compliance gate here).
- **Autofill-service-class exception:** password-manager/autofill apps request `BIND_AUTOFILL_SERVICE` via `ACTION_REQUEST_SET_AUTOFILL_SERVICE` — another Settings-mediated grant, not a runtime dialog. Pair it with `FLAG_SECURE` on every screen that renders a stored credential; the underlying secret store still follows PART 6's secret-storage rules regardless of this exception. Plain AOSP API, no Play Services tie, no F-Droid anti-feature.
- **Companion-device-class exception:** apps that pair with a specific external device (wearables, BLE peripherals, smart-home hubs) via `CompanionDeviceManager.associate()` get an OS-level exemption most direct-scan implementations miss — once a device is associated, subsequent BLE scans tied to that association skip `ACCESS_FINE_LOCATION` entirely, unlike a raw `BluetoothLeScanner` scan (which needs it pre-API 31, and `BLUETOOTH_SCAN` with `usesPermissionFlags="neverForLocation"` on API 31+ when the scan doesn't derive location). Prefer the CDM association flow over a location-gated scan for this class of app: it's narrower (one named device, not "see all nearby BLE"), it's a plain AOSP API, and it avoids requesting a permission the feature doesn't conceptually need.
- **Health-Connect-class exception:** health/fitness apps whose core, declared feature reads or writes health data use the Health Connect API (`androidx.health.connect`, an on-device AOSP data store, not a Play Services API) instead of the runtime-permission model above — each data type (steps, heart rate, sleep, etc.) is its own granular permission requested through Health Connect's own consent screen. Justify each requested data type in IDEA.md same as any permission; request lazily per data type with a graceful per-type denial path, never an all-or-nothing gate. Document in IDEA.md that Health Connect itself must be present (pre-installed on modern AOSP/most ROMs; where absent, prompt the user to install it from any source — availability varies by ROM, unlike a Play Services dependency this is a missing on-device component, not a missing service).

## Crash reporting

- **Opt-in only, default OFF** — same rule as all telemetry.
- Default mechanism: on-device crash log (`Thread.setDefaultUncaughtExceptionHandler` → sanitized log through the project `Logger`) with a user-triggered "export/share crash report" action; ACRA-style self-hosted endpoint is the IDEA.md opt-in.
- Never Crashlytics/Firebase — conflicts with the no-Play-Services rule.
- Crash reports pass credential masking (PART 6) before write or send.

## Canonical user-flow documentation

Every non-trivial user flow (onboarding, primary task, import/export) is documented in IDEA.md as a numbered step list and kept current — flows are the ground truth for UI tests (PART 11).

## Error surfaces

- Recoverable errors → Snackbar with action where possible.
- Blocking errors → Material dialog with a specific, actionable message; never raw exception text.
- All errors logged through the project `Logger` with credential masking (PART 6).

---

# PART 3: PROJECT STRUCTURE

```
{project_dir}/
├── settings.gradle               # root Gradle settings (includes `:app`)
├── build.gradle                  # root Gradle build
├── gradle.properties
├── gradlew                       # Gradle wrapper (committed)
├── gradle/wrapper/               # wrapper properties + jar (committed)
├── app/                          # single Gradle module, unless IDEA.md declares another layout (PART 0)
│   ├── build.gradle
│   ├── proguard-rules.pro        # release keep rules
│   ├── proguard-fdroid.pro       # extra rules for reproducible F-Droid flavor
│   ├── schemas/                  # exported Room schema JSON (committed)
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── java/{app_id_path}/   # Kotlin sources (package = {app_id})
│       │   ├── res/                  # layouts, values, xml prefs, menus
│       │   └── assets/               # fonts, in-app docs (whats_new.md)
│       ├── test/                     # JVM unit tests
│       └── androidTest/              # instrumented/UI tests
├── docker/
│   ├── Dockerfile                # optional runtime/CI helpers — NOT a toolchain image
│   └── docker-compose.yml        # optional test-service containers
├── scripts/                      # build/install/emulator/release helpers
├── deps/                         # optional: committed, project-specific support files not part of the build/release output (e.g. scripts or Dockerfiles for building a dependency) — never a cache or temp/output dir; a dependency built here is not a Gradle module of the project unless IDEA.md declares it in the module layout
├── metadata/                     # F-Droid metadata ({app_id}.yml)

├── Makefile
├── .github/                      # workflows, CODEOWNERS, SECURITY.md, dependency-check-suppressions.xml, trufflehog-exclude.txt
├── .gitea/workflows/  .forgejo/workflows/  .gitlab-ci.yml  Jenkinsfile
├── renovate.json
├── release.txt                   # optional local-build version (Makefile only; empty = devel rule)
├── .gitignore                    # required; cover `.gradle/`, local secret/key files, and runtime artifacts; APK outputs stay outside the checkout at `$PROJECT_TMP_DIR/android/build/`
├── AI.md                         # this spec (read-only)
├── IDEA.md                       # project variables + business decisions
├── SPEC.md                       # optional rule overrides; may be empty
├── CLAUDE.md                     # short loader
├── AGENTS.md                     # identical copy of CLAUDE.md, for non-Claude agents
├── CHANGELOG.md                  # Keep-a-Changelog format
├── README.md
└── LICENSE.md
```

## Package layout (under `{app_id}`)

Organize by responsibility, using plural package names (this project's convention):

| Package | Responsibility |
|---|---|
| (root) | `Application` subclass |
| `ui.activities` / `ui.fragments` / `ui.adapters` / `ui.views` | Screens and widgets |
| `storage.database` (+ `.dao`, `.entities`) | Room DB, DAOs, entities |
| `storage.preferences` | Typed preference access |
| `crypto` / `crypto.storage` | Key handling, Keystore-backed secret storage |
| `services` | Foreground services, exported intent services |
| `background` | WorkManager workers, boot receivers |
| `sync` | Optional SAF/cloud sync engine (PART 10) |
| `backup` | Export/import (PART 10) |
| `accessibility` | TalkBack, contrast, keyboard-nav helpers |
| `themes` | Theme model, manager, validator |
| `utils` | `Logger`, `NotificationHelper`, small helpers |
| `platform` | SDK-version shims |

Feature-specific packages (the app's actual domain) sit alongside these; document them in IDEA.md, not here.

## Root-file rules

- `keystore.jks` is dev-only, generated locally on demand by `scripts/generate-keystore.sh`, listed in `.gitignore`, and **never committed** (`.jks` is a globally forbidden extension); production signing comes from CI secrets (PART 13).
- Use the one stable project temp root `${TMPDIR:-$HOME/.local/tmp}/{project_org}/{internal_name}/`; never create a per-run project root or put caches/build outputs in the checkout. Use `$PROJECT_TMP_DIR/android/gradle` for `GRADLE_USER_HOME`, `$PROJECT_TMP_DIR/android/build` for every module's build directory, and `$PROJECT_TMP_DIR/runs/{run-id}/` for temporary test/runtime output. Unique run directories may exist only under that root and must be removed after use.

---

# PART 4: TOOLCHAIN, BUILD & DOCKER

## Versions

Resolve **current stable versions at bootstrap** (fetch, never guess) and record them in IDEA.md. Known-good baseline class:

| Component | Baseline |
|---|---|
| Kotlin | 2.x current stable |
| Android Gradle Plugin | Latest stable version compatible with the selected toolchain image's Gradle version |
| Gradle | wrapper pinned to the selected toolchain image's `GRADLE_VERSION`; verify that the AGP compatibility table accepts this pairing |
| JDK | 17 (temurin — `JAVA_HOME=/opt/jdk-17` in the toolchain image) |
| compileSdk / targetSdk | current stable platform (a platform the toolchain image ships) |
| minSdk | `{min_sdk}` (default 24) |
| CMake / NDK (native projects only) | the versions baked into the toolchain image (`$ANDROID_CMAKE_VERSION` / `$ANDROID_NDK_VERSION`) — pin the same in `app/build.gradle` |

Version bumps are their own commits, verified with `make check` before anything else changes.

## Toolchain image — `casjaysdev/android:latest`

All Android CI jobs and containerized builds use this maintained image by default. Built from `dockersrc/android` on the CasjaysDev debian base, it ships: Temurin JDK 17 (`JAVA_HOME=/opt/jdk-17`), the Android SDK at `/opt/android-sdk` (`ANDROID_HOME`/`ANDROID_SDK_ROOT`) with cmdline-tools, platform-tools, and pinned platforms, build-tools, `cmake`, and NDK baked in, a pre-warmed Gradle wrapper distribution (unpacked under `/root/.gradle`), the GitHub CLI (`gh`) and the Gitea CLI (`tea`) for release-managing jobs, the Kotlin compiler (`kotlinc`), `shellcheck`, `shfmt`, and `git`/`curl`/`wget`/`unzip`/`gnupg` — `gradle`, build-tools, `cmake`, and the NDK LLVM toolchain are all on `PATH`, and CI jobs run inside the container and must never inline-install tools (PART 12). Tool versions are pinned in the image and exported as env vars — discover them at runtime (`$GRADLE_VERSION`, `$ANDROID_BUILD_TOOLS_VERSION`, `$ANDROID_CMAKE_VERSION`, `$ANDROID_NDK_VERSION`; installed platforms via `sdkmanager --list_installed`) instead of hardcoding, and align the project's Gradle wrapper, `compileSdk`, and NDK/CMake pins to what the selected image ships. Verify the AGP/Gradle pair against Google's current AGP compatibility table. Selection precedence (first match):

1. Image declared by the project in IDEA.md/SPEC.md/AI.md
2. Project `docker/Dockerfile.build` if it exists (escape hatch below)
3. `casjaysdev/android:latest`

**Android defaults to NO `docker/Dockerfile.build` or `build-toolchain.yml`.** A `Dockerfile.build` is allowed only for a genuine custom need the maintained image cannot satisfy — an NDK-heavy native build pinned to an exotic NDK, a proprietary vendor SDK, or an AGP version whose required Gradle version is unavailable in the maintained image. It MUST be `FROM casjaysdev/android:latest` (extend, never replace). For a custom Gradle version, install it in this image, set `GRADLE_VERSION` to that exact installed version, and pre-warm the wrapper distribution used by `gradle-wrapper.properties`; the project wrapper must match it. Set IDEA.md `build_image` to the resulting image so local builds and CI use the same toolchain. Document the reason in a comment at the top of `Dockerfile.build`.

This picks the toolchain image only; any runtime/service image the project ships is a separate decision.

## Build types and flavors

| Variant | Purpose |
|---|---|
| `debug` | Local dev; debuggable; `.debug` applicationId suffix optional |
| `release` | Shipped build; R8 minify + shrinkResources; signed |
| `devel` | Devel-channel build (PART 13): `release` configuration plus devel/debug features and the Debug Log enabled via `BuildConfig` flags (`DEVEL`, `DEBUG_LOG`); not debuggable; signed; Logger sanitation (PART 6) applies here too — the Debug Log is never exempt |
| `fdroidRelease` | Reproducible flavor for F-Droid (PART 13) — only if the app targets F-Droid |

## APK splits and naming

ABI splits ON for release. Rename outputs with simplified arch tags:

| ABI | Artifact |
|---|---|
| `arm64-v8a` | `{project_name}-android-arm64.apk` |
| `armeabi-v7a` | `{project_name}-android-arm.apk` |
| `x86_64` | `{project_name}-android-amd64.apk` |
| `x86` | `{project_name}-android-x86.apk` |
| universal | `{project_name}-android-universal.apk` |

## Dependency rules

- Every dependency respects `minSdk` or is version-guarded.
- No Google Play Services (see PART 0 NEVER list) unless IDEA.md opts in.
- No snapshot/dynamic versions (`+`); pin exact versions; Renovate keeps them current.
- Room schema export ON (`app/schemas/` committed).
- OWASP DependencyCheck runs in release CI when `NVD_API_KEY` is set; CVSS ≥ 7.0 fails the build. Without the key it is skipped, never failed (PART 12).
- **Pre-flight before adding any new dependency:** check its vulnerability status first (OWASP DependencyCheck locally, or the upstream advisory feed). Never add a dependency carrying an unpatched critical/high CVE; if no unaffected version exists, record the decision and the mitigating controls in IDEA.md.

## Make targets (canonical set)

**Eight targets (`help`, `check`, `build`, `release`, `lint`, `test`, `install`, `clean`). DO NOT ADD MORE.**

| Target | Effect | Output |
|---|---|---|
| `help` | list targets | stdout |
| `check` | compile + `ktlint`/`detekt` lint + JVM unit tests inside Docker (fast, device-free gate) | stdout |
| `build` | debug APKs inside Docker | `$PROJECT_TMP_DIR/android/build/` |
| `release` | release APKs inside Docker (local verification only — real releases are CI) | `$PROJECT_TMP_DIR/android/build/` |
| `lint` | `ktlint`/`detekt` inside Docker, no tests | stdout |
| `test` | everything in `check` plus instrumented/UI tests when an emulator/device is reachable | report |
| `install` | `adb install -r` universal APK (device path — skip when adb absent) | device |
| `clean` | remove `$PROJECT_TMP_DIR/android/build/` only; cache cleanup is separate | — |

Every Android module must set its Gradle build directory outside the checkout. In the root `build.gradle`, configure the root and subprojects before tasks are realized:

```groovy
def projectTmpDir = System.getenv('PROJECT_TMP_DIR')
if (projectTmpDir == null) {
    throw new GradleException('PROJECT_TMP_DIR must point to the project temp root')
}

allprojects {
    layout.buildDirectory.set(file("${projectTmpDir}/android/build/${path.replace(':', '/')}"))
}
```

## Docker run pattern

```make
DOCKER_IMAGE ?= casjaysdev/android:latest
PROJECT_NAME ?= {project_name}
PROJECT_ORG ?= {project_org}
INTERNAL_NAME ?= {internal_name}
# 8g like the go and rust templates: a full test run is killed (exit 137) at 4g and passes at 6g, and 8g leaves headroom for the Gradle and Kotlin daemons
DOCKER_MEM   ?= 8g
DOCKER_CPUS  ?= 2


# CPU weight under contention (Docker's default is 1024): a build never starves the host's other work
DOCKER_CPU_SHARES ?= 256
TMP_ROOT ?= $(if $(TMPDIR),$(TMPDIR),$(HOME)/.local/tmp)
PROJECT_TMP_DIR ?= $(TMP_ROOT)/$(PROJECT_ORG)/$(INTERNAL_NAME)
# Local builds only: VERSION env > non-empty release.txt > devel rule (short commit id, build time %Y%m%d%H%M outside git)
VERSION      ?= $(shell v=; [ -r release.txt ] && v=$$(tr -d '[:space:]' < release.txt); if [ -n "$$v" ]; then echo "$$v"; else git rev-parse --short=7 HEAD 2>/dev/null || date -u +%Y%m%d%H%M; fi)
# Evaluated once, so every target of one run builds the same version
VERSION := $(VERSION)
BUILD_EPOCH  := $(shell date -u +%s)
# Size cap of the build outputs plus the Gradle build cache in MB (20 GB); a run at or over it empties both first
BUILD_MAX_MB ?= 20480
TRIM_BUILD   = { [ $$(du -smc /project-tmp/android/build /project-tmp/android/gradle/caches/build-cache-* 2>/dev/null | tail -n 1 | cut -f1) -lt $(BUILD_MAX_MB) ] || rm -rf /project-tmp/android/build/* /project-tmp/android/gradle/caches/build-cache-*; }

build:
	@mkdir -p $(PROJECT_TMP_DIR)/android/gradle $(PROJECT_TMP_DIR)/android/build
	docker run --rm --name {project_name}-$$(head -c6 /dev/urandom | od -An -tx1 | tr -d ' \n' | cut -c1-8) \
	  --memory=$(DOCKER_MEM) --cpus=$(DOCKER_CPUS) --cpu-shares=$(DOCKER_CPU_SHARES) \
	  -v $(PWD):/workspace -v $(PROJECT_TMP_DIR):/project-tmp -w /workspace \
	  -e PROJECT_TMP_DIR=/project-tmp -e GRADLE_USER_HOME=/project-tmp/android/gradle \
	  -e VERSION=$(VERSION) -e BUILD_EPOCH=$(BUILD_EPOCH) \
	  $(DOCKER_IMAGE) \
	  sh -c 'mkdir -p /project-tmp/android/gradle /project-tmp/android/build; [ -d /project-tmp/android/gradle/wrapper ] || cp -a /root/.gradle/wrapper /project-tmp/android/gradle/; $(TRIM_BUILD); ./gradlew assembleDebug'
```

Rules:
- Source tree → `/workspace`; the single project Gradle cache → `GRADLE_USER_HOME=/project-tmp/android/gradle`; all module build outputs → `/project-tmp/android/build` (configure each module's `layout.buildDirectory` from `PROJECT_TMP_DIR`).
- **Size cap:** every Gradle run (`build`, `release`, `test`, `check`) first runs `TRIM_BUILD`, which empties the build outputs and the Gradle build cache once together they reach `BUILD_MAX_MB` (20 GB); downloaded dependencies and the wrapper stay.
- The image's pre-warmed wrapper distribution lives at `/root/.gradle`; seed it once into the canonical Gradle cache: `mkdir -p /project-tmp/android/gradle; [ -d /project-tmp/android/gradle/wrapper ] || cp -a /root/.gradle/wrapper /project-tmp/android/gradle/` as the first container step.
- **Never volume-mount `/opt/android-sdk`** — it overlays the baked SDK. `ANDROID_HOME` is preset in the image.
- `--rm --name {project_name}-{8 hex characters}` on every run (EXACTLY 8 lowercase hex characters, the suffix of the sample: `head -c6 /dev/urandom | od -An -tx1 | tr -d ' \n' | cut -c1-8`); resource limits always set; never `-it` for batch commands.
- At most ONE run per project: one toolchain container plus the sidecars it declares, started after it and removed before it ends; no container is kept alive to be entered later (`sleep infinity`).
- Native (JNI/NDK) projects: `cmake`/`ndk` versions are pinned in `app/build.gradle` AND pre-baked into the toolchain image at those same versions — Gradle must never lazily download SDK components mid-build (nondeterministic, and corrupt mid-build `sdkmanager` downloads are a known CI flake).
- The container receives `VERSION` and `BUILD_EPOCH` as `-e` flags on every Gradle run (they feed `versionName`/`versionCode`, PART 13 → Versioning), plus `KEYSTORE_PASSWORD`/`KEY_PASSWORD` for signed builds.
- In Makefiles use `$(PWD)`; in direct shell commands use `$PWD` (never `$(pwd)`).
- Test-service containers (a test sshd, a mock API) run on an isolated named network `{project_name}-XXXXXXXX` (8 lowercase hex characters, never a fixed name) removed by exact name after its containers when the tests end, even on failure.

---

# PART 5: STORAGE & DATABASE

The Room/database sections apply only if the IDEA.md `### Applicability` matrix declares `database: yes`. The Preferences and Files sections apply to every app.

## Room

- One `RoomDatabase` subclass; version constant is the single source of truth.
- `exportSchema = true`; `app/schemas/` JSON committed with every version bump.
- DAOs are suspend-first; no `allowMainThreadQueries()`.
- **Queries are always parameterized.** Use `@Query` with `:named` bind parameters; never build SQL by string concatenation or interpolation. `@RawQuery`/`SupportSQLiteQuery` is a last resort — when unavoidable, the SQL text is a fixed literal and every value goes through the `bindArgs` array; identifiers (table/column names) are never taken from user input.

## Schema changes

1. Bump the `version` constant.
2. A new table, a new nullable or defaulted column, or a new index ships as a `Migration(N, N+1)` that only adds it, registered in the `databaseBuilder` chain; it is deleted when the reset cutoff moves past its release. That is the only schema statement an existing database ever gets.
3. Any other change (a rename, a removed column, a type or constraint change, moving data) moves the reset cutoff instead; there is no conversion code.
4. `make check` to trigger schema export, and commit the updated `app/schemas/` JSON in the same commit.

**Never destructive-migrate.** No `fallbackToDestructiveMigration()` in any variant: only the reset of "No Migrations" deletes data. A database Room cannot open (reset off, install older than the cutoff) is left untouched; the app does not crash but shows an error screen that says the install is too old and that clearing app data or reinstalling starts fresh.

## No Migrations

**This specification carries migration support and, for now, no migrations.** No migration step, legacy preference key, legacy column, legacy table, renamed-file upgrade or older backup format exists, and none is added until the user declares that migrations start at a named specification version, which is when the reset is turned off.

- **The app supports migrations:** it carries an ordered list of data-migration steps, a runner that applies the steps newer than `app.spec_version` once the database opens, and a test that runs a fixture step. The list is empty while migrations are off, and the runner then does nothing and writes nothing. After a step succeeds the runner writes that step's version as the record, so a completed step never runs again; a failed step leaves the record and runs again at the next start, so every step is safe to repeat. A test hands the runner its fixture step; the shipped list holds none. The additive `Migration(N, N+1)` of "Schema changes" is Room's form of the additive schema step, not a data migration.
- **Actual migrations are removed:** a project that carries any deletes them (data-migration steps, Room migrations for changes made before the reset cutoff, `SharedPreferencesMigration` and other key or store conversions, data conversions and backfills, legacy key, path and format handling, table rebuilds, older backup-format readers, and their tests and documentation); the list, the runner and its test stay, and every schema is written in its final form
- **Why a reset, and what the project does meanwhile.** The changes are too large to migrate, so existing installs are reset instead. While migrations are off the project removes every existing migration and the compatibility code around it, keeps the migration list and runner (rewritten clean, with no step), writes every schema, key and name in its final form, cleans up the code, renames and fixes what is wrong and fixes every bug it finds; nothing is written to keep an old form, name or file working.
- **Unknown preference keys are removed:** a key neither this specification nor IDEA.md defines is deleted from the store when it is loaded
- The title line of this specification ends with its version, `{major}.{minor}.{%Y%m%d%H%M}`.
- The **reset cutoff** is `202612311211`. It moves only when a change to this specification alters a setting or the database schema. This specification's cutoff is never later than the timestamp of its title line, so an install made from this version is never below it; a project's `reset_cutoff` may be later, a future time included.
- At first run the app records the title line's `%Y%m%d%H%M` as the preference `app.spec_version`. The value is the constant `BuildConfig.{PROJECT_NAME}_SPEC_VERSION`, and a test fails when it disagrees with the title line of `AI.md`. The value actually written is the later of it and a `reset_cutoff` of `SPEC.md` that has been reached; like every use of that line, it counts only while `app_reset` is truthy. A `reset_floor` always counts: the value written is never older than it. A first run is a start that finds neither a record nor anything the application stored before (a database, or a file in its data directory); a missing config file alone does not make it one; it writes the record whether or not `app_reset` is on. An install that already exists gets a record written only by a reset or by the migration runner, so with the reset off a missing or older record stays as it is and a later enabled reset still finds it.
- **Reset is step 0 of startup, then startup runs as normal.** It deletes only for a project whose `SPEC.md` sets `app_reset` or a `reset_floor` (below); without either it only reads the record, gives the one WARN for an install older than the cutoff and goes on. It runs in `Application.onCreate()` before anything opens the database or reads another preference (libraries that open a database of their own, WorkManager included, are initialized on demand, after it), and only in this order:
  1. **Read the record.** An install that has run has a record, a database or stored files; a first start has none and is never wiped. The install is **stale** when its record is missing or older than the cutoff. When it is not stale, startup goes on.
  2. **Wipe the app's own data.** Delete the app's Keystore entries, its databases, its other preference files and everything in its files, no-backup, cache, code-cache and app-specific external directories, device-protected storage included. **Kept, when they exist:** the `ssl/`, `tor/` and `i2p/` directories and an audit log kept as files; an audit log stored in a database is deleted with the database. A symbolic link is removed and never followed. Nothing outside app-private and app-specific storage is ever touched: exports, backups and every file the user chose through SAF, and shared storage (a file-manager-class app included), stay.
  3. **Clear the record's store last,** in one atomic edit that also writes `app.spec_version` as at first run, so an interrupted wipe runs again.
  4. **Continue as normal.** Log one WARN naming the recorded and required versions; everything after is an ordinary first run.
- An install at or after the cutoff is never reset.
- **The reset is destructive and asks for no confirmation.** When `SPEC.md` turns it on, it overrides the confirmation rules for destructive actions. The project's README and documentation say so plainly: what is deleted, what is kept, and that there is no backup to restore afterwards.
- **The reset is off unless `SPEC.md` turns it on (NON-NEGOTIABLE).** These rules delete data, so they apply to a project only when its `SPEC.md` holds this override, and never otherwise:

  ```markdown
  ## App reset

  app_reset: true
  reset_cutoff: 202601311200
  ```

  - **Only this, only there.** The line `app_reset:` stands under the heading `## App reset` of `SPEC.md`, outside code blocks and comments, with a truthy value ("Boolean Handling"). No file, an absent section or line, a falsey, empty or unrecognized value, or two lines that disagree all mean off. `AI.md` (the example above included), `IDEA.md`, `TODO.AI.md`, a configuration key, an environment variable, a CLI flag and an API call can never turn it on.
  - **The AI sets and removes it, for two reasons only.** The temporary rule below, and the user asking to turn the reset on or off or to force one; where the two differ the user's word wins. Beyond these, its only write is a newer `reset_cutoff` for a breaking change in a project that already has the reset on (below); it has no other ground to write these lines and never proposes a reset as a fix; the check of `SPEC.md` after a newer cutoff leaves it as it is.
  - **Decided at build time.** The APK carries one constant, `BuildConfig.APP_RESET`, set from `SPEC.md` when it is built and `false` by default. With `false` and no floor, step 0 changes nothing (the record of a first run is written by normal startup, not by step 0): it only reads the record to give the one WARN below, and drops and deletes nothing. A test fails when the constant and `SPEC.md` disagree.
  - **Off and behind the cutoff:** an install older than the `reset_floor` below is reset; any other is left as it is, one WARN says it is older than the cutoff and `app_reset` is not set, and startup continues.
  - **On:** an install is still reset only when its record is older than the cutoff, so a restart never resets it twice.
  - **`reset_cutoff` (optional).** A `%Y%m%d%H%M` under the same heading, read only while `app_reset` is truthy. The cutoff in force is the later of it and this specification's, and the value recorded at first run is the later of it and the title line's timestamp, so one value resets an install exactly once. The AI sets a newer value (the current time, `date -u +%Y%m%d%H%M`) when the user asks for another reset, or for the point the user names, and on its own, in the same commit, whenever it makes a breaking change in a project whose `app_reset` is truthy: a setting or the database schema changes in a way an existing install cannot take as it is (a rename, a removal, a type or constraint change, data that would have to move). An addition with a default is not one. A date or time the user gives in any form (`10pm two days from now`, `jan 16, 26`, `tonight`) is converted by the AI to `YYYYMMDDHHMM`: it is read as the user's local time and written in UTC, a date without a time means 00:00, a date without a year the current year, and the AI states the result back in both, asking only when the words fit two different moments. A value in the future is allowed and takes effect when that time is reached: until then it counts neither in the comparison nor in the value recorded at first run, so the first start after it resets an install made before it. A value that is not twelve digits fails the build. It is set at build time as the constant `BuildConfig.APP_RESET_CUTOFF`.
  - **`reset_floor`: installs from before migrations are always reset.** When the user has the reset turned off so that migrations start, the AI sets `app_reset: false` and writes `reset_floor: {the cutoff then in force}` under the same heading, in the same commit. From then on an install whose record is missing or older than the floor is reset in every later build, whatever `app_reset` says and however many builds it skipped; an install at or above the floor is never reset and is migrated. The floor is never lowered or removed, it is set at build time as the constant `AppResetFloor`, and a project that never had the reset on has none. While `app_reset` is off, the floor is the cutoff the steps below compare against.
  - **Turning it off:** `app_reset: false` together with `reset_floor`, as above; the section then stays in `SPEC.md`. A project that never had the reset on removes the section, or keeps `app_reset: false`.
- **Temporary, while migrations are off: the AI turns the reset on.** A new project, one with no application code when the AI first works on it, has no install to reset: the AI adds nothing there. In every other project the AI adds the override to `SPEC.md` (creating the file when there is none) when it next works on the project, with the extra line `set_by: specification` under the same heading. It adds nothing when `SPEC.md` already has an `app_reset` line, and never changes a line the user decided, `app_reset: false` included. When this specification no longer holds this paragraph, the AI turns every `## App reset` section marked `set_by: specification` into `app_reset: false` with its `reset_floor`, as above.
- **A newer reset cutoff also regenerates the project's Markdown.** The AI reads and does everything in PARTS 0–4 again: every Markdown file this specification has the project generate (loaders, `.claude/rules/`, README, license notices) is regenerated from the current `AI.md`, and generated rules and files it no longer defines are removed; a hand-written document is brought up to date, not deleted. `AI.md` is never changed by this. `IDEA.md` is not regenerated but is updated wherever it relies on a rule, key, name or feature of an older `AI.md`, without changing the product it describes. `SPEC.md` is checked against the current `AI.md`: an entry that is now covered or contradicted is removed or corrected. `TODO.AI.md` keeps only items that still apply. The regenerated `CLAUDE.md` records the cutoff, so this happens once per cutoff.

## Preferences

- A single typed preference wrapper owns all keys and defaults — no raw store access outside it.
- **New apps:** Preferences DataStore behind that wrapper (Flow-based reads, suspend writes). **Existing apps** may keep `SharedPreferences`; switching stores is a declared IDEA.md task, values are not copied across ("No Migrations"), and the same key is never read from both stores.
- **A `views` app binds `PreferenceFragmentCompat` to the wrapper, never around it:** the screen sets a `PreferenceDataStore` that is only an adapter onto the wrapper (it reads the wrapper's current values, writes through the wrapper's setters, and holds no key or default of its own), and the preference XML carries no `android:defaultValue` and no key that is not in the IDEA.md `### Preferences` table, so the default stays defined ONCE in the wrapper and the wrapper's DataStore stays the only store.
- Preference keys are stable identifiers: never rename a shipped key. A key that must change, or that does not follow the scheme below, is renamed without copying its value, the old key is removed as unknown, and the reset cutoff moves ("No Migrations").
- Key names follow the template scheme: `{section}.{key}` or `{section}.{group}.{key}`, up to four levels when a group is well named, short singular sections (`ui`, `net`, `sync`), lower-case words, `_` only inside one setting's name. Every key, its type and its default is defined ONCE in the wrapper and listed ONCE in the IDEA.md `### Preferences` table; a wrapper test asserts each default against the table, and a key outside the table is a defect.
- Runtime-only state (open tabs, per-device caches) never goes in synced/backed-up storage.

## Files

- App-private storage by default; SAF (`ACTION_OPEN_DOCUMENT` / `ACTION_CREATE_DOCUMENT`) for anything user-visible — never request broad storage permissions, except the file-manager-class exception in "Runtime permissions" (PART 2) when unrestricted filesystem access is the app's core declared feature.
- Exported files use documented, versioned formats (JSON with a `version` field, or ZIP with a manifest).
- Creating and checking paths: "Path Checks" below

### Path Checks

**Check the type, not just the name. This is the one place for the rules about what a path must be before it is used; other rules point here.**

| Expected | Test |
|----------|------|
| Directory, or a link to one | `test -d` |
| Regular file, or a link to one | `test -f` |
| Program to run | `test -f` and `test -x` |
| Socket, named pipe | `test -S`, `test -p` |
| Anything | `test -e` |
| Nothing | `! -e` and `! -L`: a broken link fails `-e` but still occupies the name |

In code: `File.isDirectory`, `File.isFile` and `File.exists`, which follow links; for "nothing", `!File.exists()` and no link of that name (`Files.isSymbolicLink`).

- **Missing:** a directory or file that may be created is created, with its parent directories; anything required that cannot be created is an error naming the path
- **Wrong type:** an error that names the path, what was expected and what was found. It is never deleted, renamed or replaced to make it fit, with the one exception of "A file where a directory belongs"
- **Not expected:** where nothing should be there, something there is an error or is left alone, never overwritten
- **A check that fails for another reason** (permission denied, I/O error) is an error, not "missing"
- **Links** count as what they point to, except where another rule of this document says a link is not followed or not accepted; a link is never replaced by a real file or directory
- **Where another user or process could swap the path,** check what was actually opened (the handle), not only the name
- **App-private storage** (files, cache, no-backup): anything missing below it is created by whatever needs it; the app never fails merely because a directory is missing, and being unable to create one with free space available is a bug in the app
- A `content://` URI is not a path: these tests do not apply to it

**A file where a directory belongs.** It is deleted and the directory created, and only when every one of these is true:

- the path is, or is inside, app-private storage (files, cache, no-backup). Where it is does the deciding, not how it was named: a flag, variable or setting that points elsewhere never makes a file there deletable
- what is there is a regular file: not a socket, pipe or device
- the deletion is logged as a warning naming the path

In doubt, do not delete: report the wrong type. The reverse never applies: a directory where a file is expected is never deleted.

| Found where a directory is expected | Action |
|-------------------------------------|--------|
| `files/exports` is a regular file | Delete it, create the directory, log it |
| A path or URI outside app-private storage that the user chose | **Do not delete.** Error naming the path |

---

# PART 6: SECURITY & CRYPTO

## Secret storage

- All credentials (passwords, tokens, passphrases, private keys) live in a Keystore-backed store: AES-256-GCM with keys generated in the **Android Keystore** (`KeyGenParameterSpec`, `setUserAuthenticationRequired` where the UX allows).
- One `SecurePasswordManager`-style class owns encrypt/decrypt/store/retrieve; no ad-hoc crypto anywhere else.
- Key aliases are namespaced per credential type: `{type}_{entityId}`.
- **DB columns never hold secrets** (PART 0). Backups/exports that include secrets encrypt them with a user-supplied password (PBKDF: Argon2id where available via BouncyCastle, else PBKDF2-HMAC-SHA256 with high iteration count) — the user decides whether to include them at all.
- **Post-quantum readiness:** AES-256-GCM, SHA-256 and a 256-bit key derived from the user's password keep about 128 bits against a quantum attacker, so they stay; no AES-128 and no shorter key for anything that must last. Backups, exports and the sync package carry an algorithm and version tag, so every file says what protected it, and a post-quantum algorithm is used as a hybrid with the classical one.

## Storage levels

Offer per-credential persistence levels where secrets are cached:
`NEVER` (always prompt) · `SESSION_ONLY` (cleared on process death) · `ENCRYPTED` (Keystore-persisted, optional biometric gate, no expiry).

**`ENCRYPTED` credentials never expire — no TTL.** `ENCRYPTED` means persisted until the user explicitly removes the credential or the app is uninstalled. Re-authentication (biometric or device credential) gates *read access* to an already-stored credential and is never an automatic deletion timer: a silent delete would surface only as a lost saved password. A time-boxed credential is `SESSION_ONLY` or a new, explicitly named persistence level, never a TTL on `ENCRYPTED`.

## Hardening defaults

- `FLAG_SECURE` on screens showing secrets (toggleable).
- Clipboard auto-clear timeout after copying sensitive values — **ownership-checked, never a blind wall-clock clear.** On copy, record a reference to what was placed on the clipboard (a hash of the copied value, or the `ClipDescription` timestamp where the platform exposes one); when the timer fires, compare the clipboard's *current* primary clip with that reference and clear only on a match. If the content changed (this app's own later copy counts as a change), skip the clear silently: a clipboard value this app never set is never wiped. Never clear on timeout alone without re-checking ownership.
- Certificate/host trust: TOFU with explicit user confirmation on change; never silent trust-all. TLS bypass, if offered, is per-entity opt-in with a warning.
- Constant-time comparison for any secret verification.
- Logger sanitizes: regex-masks anything matching credential patterns; never log raw tokens.
- Exported components (`exported="true"`) are the exception, individually justified, and validate every incoming extra.

## Biometric

`BiometricPrompt` with device-credential fallback; biometric gates unlock the Keystore-backed store — biometrics never replace encryption.

---

# PART 7: UI, THEMING, ACCESSIBILITY, I18N

## UI/UX When a Detail Is Not Defined

**This PART defines the UI in detail; no project spells out every screen. When a UI detail is not defined, do not ask and do not invent a new style: find the closest thing this specification already defines, follow it as the example, and stay consistent with the app's own existing screens.** Asking covers behavior and data (what a feature does, what it shows, who may use it); how a screen looks and behaves is decided from this table.

| When you need… | Model it on |
|---|---|
| A new screen | "Screens", "Layout rules", "Form factors" and the project's nearest existing screen |
| A visual element | "Reuse Before Creating" (Material 3 components first), "Theming" |
| Loading, empty, error and success states | "Content & Feedback States", "Error surfaces" |
| Gestures, motion and interaction | "Dynamic Interaction" |
| Wording, numbers, dates, sizes | "Human-Readable Values (User-Facing Output)", "I18N" |
| Accessibility | "Accessibility (required, not optional)" |

**When nothing similar exists,** decide in this order: (1) the project's own existing screens and components, (2) the closest pattern in the table above, (3) the Material 3 and Android design guidelines (what users already know from well-made Android apps), (4) the user's main task first and most prominent, content before chrome, no decorative block, (5) every state handled (loading, empty, error, success). Accessibility, the theme's color tokens and support for every form factor are never traded away.

**Ask only product questions** (what a feature does, which data it shows, who may use it). Never ask about spacing, placement, wording style or which component to use: decide, and turn a new pattern that will repeat into a reusable component.

## Theming

- Material 3, dark mode default, `dark`/`light`/`auto` selectable. The user's choice is stored in the preference wrapper (PART 5) and always wins over the system setting; `auto` follows the system dark-mode setting live, with no restart.
- Never hardcode colors: theme attributes + a central theme definition. If the app has user-selectable themes, model them as a data class (name, isDark, semantic colors, optional palette) with a `ThemeManager` exposing the current theme as `StateFlow`.
- Contrast validation for user-created/custom themes: WCAG 2.1 AA (4.5:1) minimum, AAA (7:1) advisory; surface issues in the theme editor in real time.

### Color tokens → Material 3 `ColorScheme`

The table below is the complete palette and the only one an Android project checks against: it carries the same `--color-*` names and hex values as the web templates, so the web and the Android app look alike. Build `lightColorScheme()`/`darkColorScheme()` from the table below, never a parallel palette; a change to the palette is made in the web templates and here in the same task (this table is the Android side; the web templates follow it). A web value that is translucent (`--color-*-bg`: 15% in dark, 12% in light over `--color-bg`) is written here as its opaque result, because a Material container is opaque:

| Token | Material 3 role | Dark hex | Light hex |
|-------|-----------------|----------|-----------|
| `--color-bg` | `background` / `surface` | `#282a36` | `#ffffff` |
| `--color-bg-secondary` | `surfaceVariant` | `#21222c` | `#f6f8fa` |
| `--color-bg-card` | `surfaceContainer` | `#2b2d3a` | `#ffffff` |
| `--color-bg-hover` | `surfaceContainerHigh` | `#343746` | `#eff2f5` |
| `--color-bg-active` | `surfaceContainerHighest` | `#44475a` | `#e6eaef` |
| `--color-text` | `onBackground` / `onSurface` | `#f8f8f2` | `#1f2328` |
| `--color-muted` | `onSurfaceVariant` | `#b8c0e0` | `#59636e` |
| `--color-border-strong` | `outline` (borders of fields and outlined buttons: a 3:1 UI part) | `#abb3c8` | `#59636e` |
| `--color-border` | `outlineVariant` (decorative dividers) | `#959bad` | `#818b98` |
| `--color-primary` | `primary` | `#e0c7ff` | `#0969da` |
| `--color-on-primary` | `onPrimary` | `#282a36` | `#ffffff` |
| `--color-primary-bg` over `--color-bg` | `primaryContainer` | `#444254` | `#e1edfb` |
| `--color-primary` (dark), `--color-info-text` (light) | `onPrimaryContainer` | `#e0c7ff` | `#0550ae` |
| `--color-secondary` | `secondary` | `#50fa7b` | `#1a7f37` |
| `--color-on-primary` | `onSecondary` | `#282a36` | `#ffffff` |
| `--color-accent` | `tertiary` | `#ffb3d9` | `#8250df` |
| `--color-on-primary` | `onTertiary` | `#282a36` | `#ffffff` |
| `--color-error` | `error` | `#ffb3b3` | `#d1242f` |
| `--color-on-error` | `onError` | `#282a36` | `#ffffff` |
| `--color-error-bg` over `--color-bg` | `errorContainer` | `#483f49` | `#f9e5e6` |
| `--color-error-text` | `onErrorContainer` | `#ffb3b3` | `#a40e26` |
| `--color-overlay` | `scrim` (opaque black in the scheme; the alpha, 60% dark and 40% light, is applied where the scrim is drawn: `colorScheme.scrim.copy(alpha = …)`) | `#000000` | `#000000` |
| `--color-success-text`, `--color-success-bg` over `--color-bg`, `--color-success` | `successFg`, `successBg`, `successBorder` (extended roles, see below) | `#50fa7b`, `#2e4940`, `#50fa7b` | `#116329`, `#e4f0e7`, `#1a7f37` |
| `--color-warning-text`, `--color-warning-bg` over `--color-bg`, `--color-warning` | `warningFg`, `warningBg`, `warningBorder` (extended) | `#ffb86c`, `#483f3e`, `#ffb86c` | `#7d4e00`, `#f3ede0`, `#7d4e00` |
| `--color-info-text`, `--color-info-bg` over `--color-bg`, `--color-info` | `infoFg`, `infoBg`, `infoBorder` (extended) | `#8be9fd`, `#374754`, `#8be9fd` | `#0550ae`, `#e1edfb`, `#0969da` |

```kotlin
// Material 3 ships no success/warning/info roles - extend the scheme with a
// second CompositionLocal instead of hardcoding a Color literal at any call site.
data class ExtendedColors(
    val successFg: Color, val successBg: Color, val successBorder: Color,
    val warningFg: Color, val warningBg: Color, val warningBorder: Color,
    val infoFg: Color, val infoBg: Color, val infoBorder: Color,
)

val LocalExtendedColors = staticCompositionLocalOf<ExtendedColors> {
    error("ExtendedColors not provided - wrap content in AppTheme")
}

@Composable
fun AppTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            background = Color(0xFF282A36), surface = Color(0xFF282A36),
            onBackground = Color(0xFFF8F8F2), onSurface = Color(0xFFF8F8F2),
            surfaceVariant = Color(0xFF21222C), onSurfaceVariant = Color(0xFFB8C0E0),
            surfaceContainer = Color(0xFF2B2D3A), surfaceContainerHigh = Color(0xFF343746), surfaceContainerHighest = Color(0xFF44475A),
            primary = Color(0xFFE0C7FF), onPrimary = Color(0xFF282A36),
            primaryContainer = Color(0xFF444254), onPrimaryContainer = Color(0xFFE0C7FF),
            secondary = Color(0xFF50FA7B), onSecondary = Color(0xFF282A36),
            tertiary = Color(0xFFFFB3D9), onTertiary = Color(0xFF282A36),
            error = Color(0xFFFFB3B3), onError = Color(0xFF282A36),
            errorContainer = Color(0xFF483F49), onErrorContainer = Color(0xFFFFB3B3),
            outline = Color(0xFFABB3C8), outlineVariant = Color(0xFF959BAD),
            scrim = Color(0xFF000000),
        )
    } else {
        lightColorScheme(
            background = Color(0xFFFFFFFF), surface = Color(0xFFFFFFFF),
            onBackground = Color(0xFF1F2328), onSurface = Color(0xFF1F2328),
            surfaceVariant = Color(0xFFF6F8FA), onSurfaceVariant = Color(0xFF59636E),
            surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFEFF2F5), surfaceContainerHighest = Color(0xFFE6EAEF),
            primary = Color(0xFF0969DA), onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFE1EDFB), onPrimaryContainer = Color(0xFF0550AE),
            secondary = Color(0xFF1A7F37), onSecondary = Color(0xFFFFFFFF),
            tertiary = Color(0xFF8250DF), onTertiary = Color(0xFFFFFFFF),
            error = Color(0xFFD1242F), onError = Color(0xFFFFFFFF),
            errorContainer = Color(0xFFF9E5E6), onErrorContainer = Color(0xFFA40E26),
            outline = Color(0xFF59636E), outlineVariant = Color(0xFF818B98),
            scrim = Color(0xFF000000),
        )
    }
    val extendedColors = if (darkTheme) {
        ExtendedColors(
            successFg = Color(0xFF50FA7B), successBg = Color(0xFF2E4940), successBorder = Color(0xFF50FA7B),
            warningFg = Color(0xFFFFB86C), warningBg = Color(0xFF483F3E), warningBorder = Color(0xFFFFB86C),
            infoFg = Color(0xFF8BE9FD), infoBg = Color(0xFF374754), infoBorder = Color(0xFF8BE9FD),
        )
    } else {
        ExtendedColors(
            successFg = Color(0xFF116329), successBg = Color(0xFFE4F0E7), successBorder = Color(0xFF1A7F37),
            warningFg = Color(0xFF7D4E00), warningBg = Color(0xFFF3EDE0), warningBorder = Color(0xFF7D4E00),
            infoFg = Color(0xFF0550AE), infoBg = Color(0xFFE1EDFB), infoBorder = Color(0xFF0969DA),
        )
    }
    CompositionLocalProvider(LocalExtendedColors provides extendedColors) {
        MaterialTheme(colorScheme = colorScheme, content = content)
    }
}
```

Rules:
- `MaterialTheme.colorScheme` is the only source for standard roles; `LocalExtendedColors.current` is the only source for success/warning/info — never a literal `Color(0x...)` at a call site (Reuse Before Creating → Styling, below).
- Dynamic Color (Material You, Android 12+) is opt-in via `dynamic_color: yes` in the IDEA.md `### Applicability` matrix; when enabled it overrides `primary`/`primaryContainer` from the user's wallpaper, and the token table above becomes the fallback for API < 31 or when the user disables Dynamic Color in-app.
- Hover and pressed states have no static color token: implement them via `Modifier.indication`/state-layer opacity over `primary` per Material 3 interaction states, never a second hardcoded color.
- Contrast is part of the token table: `outline` is the border of every text field and outlined button, so it is a UI part at 3:1 (`outlineVariant` is the decorative divider); every text pair is 4.5:1, in both themes. A Dynamic Color scheme is checked at runtime and falls back to the token table when a pair fails. The theme unit test of "Cards, switches, buttons and text" asserts every pair.
- Views-toolkit apps: the same hex values go into `res/values/colors.xml` + `res/values-night/colors.xml`, referenced from a `Theme.Material3.*` XML theme — the token table is the source of truth regardless of toolkit.

## Reuse Before Creating

**Before writing new code for anything — a function, a variable/constant, or a UI component/style — check whether an equivalent already exists in the project and reuse or extend it. Only create something new when nothing existing covers the need.** This is a general project-wide rule; it governs every artifact type and is not restricted to any one feature.

### Functions

Before writing a new function, search for an existing one with the same or similar behavior — in the same package, in existing extension functions/utility objects, in existing ViewModels/UseCases/Repositories — and call or extend it instead of re-implementing the logic. Two near-identical functions that differ only in a hardcoded value are a sign the existing function should take that value as a parameter instead of being copy-pasted.

### Variables & Constants

Before adding a new constant, preference key, or string resource, check `res/values/strings.xml`, existing `object`/`companion object` constants, and the preferences schema for one that already means the same thing. Two names for the same underlying value is a bug waiting to happen, not two separate settings.

### Components

Before building a new Composable/View or screen, check for an existing one — buttons, cards, dialogs, list items, form fields — and reuse or extend it instead of building a near-duplicate with a different name.

### Styling (Material 3 theme — not CSS)

**This is a native Android app — there is no Web CSS to reuse.** Styling reuse instead means: never invent a second color palette or a second theming mechanism alongside the central theme definition already required in Theming above.

- Always style through the existing central theme (theme attributes / the `ThemeManager`-exposed theme data class) — never a new hardcoded color literal in a Composable or layout. A genuinely new semantic color still gets added to the central theme definition, not inlined at the call site.
- Reuse existing Material 3 components (`Button`, `Card`, `TextField`, etc.) with the app's theme applied, instead of building custom-drawn equivalents that bypass the theme.

```kotlin
// CORRECT — new UI reuses the central theme's semantic color, no literal hex
Text(text = "Warning", color = MaterialTheme.colorScheme.error)
```

```kotlin
// WRONG — hardcodes a new color literal instead of reusing the theme
Text(text = "Warning", color = Color(0xFFFF5252))
```

This rule governs the entire spec — it is not restricted to the Theming section, and it is not restricted to whatever the reader might assume is the "main" screen. Every section describing a function, variable, or UI element inherits this rule automatically; sections do not need to restate it.

## Accessibility (required, not optional)

- Full TalkBack support: content descriptions everywhere, state announcements for async operations, markup stripped before screen-reader text.
- Keyboard navigation: Tab/arrow/Enter/Escape traversal, visible focus indicators, hardware-keyboard shortcuts for primary actions.
- High-contrast mode toggle applied as a palette overlay.
- Touch targets ≥ 48×48dp; a large-touch-target preference where the UI is dense.

## I18N

- All user-visible strings in `res/values/strings.xml` — zero hardcoded UI strings in code or layouts.
- Locale folders (`values-es/`, `values-fr/`, …) are added only when the translation is complete: every string of the default locale is translated, so `MissingTranslation` stays a lint error; the language picker lists only those locales.
- Dates/numbers via `java.text`/ICU formatting, never string concatenation.

## Human-Readable Values (User-Facing Output)

**Every value shown on a user-facing surface — Compose/View text, notifications, toasts — MUST be human-readable. Raw machine values belong to JSON/API payloads and logs only.**

| Kind | Rule | Examples |
|------|------|----------|
| **Durations** | Largest fitting unit, at most two units, correct singular/plural: <60 s → seconds · ≥60 s → minutes · ≥60 min → hours · ≥24 h → days | `1 second` · `45 seconds` · `3 minutes` · `2 minutes 5 seconds` · `2 hours` · `1 hour 30 minutes` · `3 days 4 hours` |
| **Sizes** | 1024 boundaries, full unit names, singular/plural, at most one decimal (drop `.0`): bytes → kilobytes → megabytes → gigabytes → terabytes | `1 byte` · `512 bytes` · `1 kilobyte` · `2.5 megabytes` · `5 gigabytes` · `1.2 terabytes` |
| **Counts** | Locale-aware thousands separators | `12,847` |
| **Timestamps** | Locale-aware via `java.text`/ICU formatting per the I18N rules above, in the device's timezone — never raw epoch values in visible text | `January 05, 2026 at 14:03:07 EST` |

| Rule | Detail |
|------|--------|
| **Shared helpers** | One implementation: `Format.duration()` / `Format.size()` / `Format.count()` in a shared util — never per-screen ad-hoc formatting |
| **i18n** | Unit names go through plural string resources (`R.plurals.*`) with per-language plural rules — never hardcoded English unit strings |
| **Raw value preserved** | UI MAY carry the machine value in a tooltip/`contentDescription` where useful; the visible text is always the human form |
| **Machine surfaces unchanged** | JSON/API fields and log files keep raw base units (seconds, bytes) — formatting is a presentation concern only |

## Layout rules

- Mobile-first, responsive to tablets and foldables (test via emulator types, PART 11).
- **views:** one layout per screen; shared row items as `item_*.xml`; dialogs as `dialog_*.xml`.
- **compose:** one screen-level composable per destination; shared row items as reusable composables; dialogs as `*Dialog` composables.
- No pixel literals for spacing — dimension resources (views) or a central spacing/dimension token object (compose).
- Safe areas: respect status bar, navigation bar, cutout/notch, and gesture-nav insets via `WindowInsets`/`Scaffold` content padding (compose) or `ViewCompat.setOnApplyWindowInsetsListener` (views) — content never draws under system chrome unless the screen intentionally goes edge-to-edge with a contrast-safe scrim behind the chrome.

## Layouts by size class

**A screen is laid out for the size class it runs in, not stretched or centered by accident. Every screen picks a screen kind, and each kind has a defined layout at every size class.** The size classes are the Material 3 `WindowSizeClass` widths: `compact` (below 600 dp), `medium` (600 to 839 dp), `expanded` (840 to 1199 dp) and `large` (1200 dp and up). Content widths are dimension tokens in the central dimension object (never a literal `dp` at a call site): `Dimens.contentXs` 448 dp, `contentSm` 640 dp, `contentMd` 896 dp, `contentLg` 1152 dp, `contentXl` 1400 dp, plus `Dimens.cardMin` 320 dp (the minimum width of a grid card) `Dimens.measure` 640 dp (the longest line of prose) and `Dimens.outputMax` 280 dp (the tallest a block of output grows before it scrolls). A `views` app holds the same values as `@dimen` resources (`content_xs` … `content_xl`, `card_min`, `measure`, `output_max`), see "Views toolkit equivalents".

| Kind | Content width | compact | medium | expanded | large |
|------|---------------|---------|--------|----------|-------|
| **Credential or one-purpose form** (sign in, unlock, confirm, one field) | `contentXs`, centered | One column, full width | Centered card | same | same: it stays narrow on purpose |
| **Settings form** (a dozen fields) | `contentMd`, centered | One column | One column | Two columns | Two columns |
| **Editor or composer** (a long input and its options) | `contentLg` | One column, the editor first | same | Editor and an options pane side by side (`ListDetailPaneScaffold` or `SupportingPaneScaffold`) | same, wider pane |
| **List or results** | `contentLg` | One column of cards; filters in a bottom sheet | `LazyVerticalGrid(GridCells.Adaptive(minSize = Dimens.cardMin))`, two columns, filters in a toolbar row | three columns, filters in a toolbar row | four columns |
| **Data or detail** (a table or key-value list with a side panel) | `contentXl` | The table scrolls horizontally inside its card | same | Table and detail pane | same |
| **Content** (about, licenses, help) | `contentMd`, one column | prose at most `Dimens.measure` | same | same | same |
| **Summary tiles** (a launcher or statistics: self-contained blocks of equal weight that do not depend on each other) | `contentXl` | One column of cards | Two columns | Three columns | Four columns; a tile that needs the row spans all columns |
| **Live list** (a dashboard of items with live status, where order and comparison matter, such as a fleet of hosts) | `contentLg` | One column | One column | One column | One column: a wider row shows more of its metrics inline, it never becomes side-by-side cards |
| **Output blocks** (the result of one command per item, per-item logs) | `contentXl` | One column | Two columns | Three columns | Four columns; each block's output is a bounded scroll region ("Columns follow the context") |
| **Preference categories** (a settings hub of pages) | `contentMd` | One pane: the category list, then the page | same | Two panes: the category list at the start, the selected page at the end | same |

| Rule | Detail |
|------|--------|
| **One content width per screen** | Every block of a screen (header, lead, filters, cards) shares one width and one start edge; a narrower block centers itself (`Modifier.widthIn(max = …)` inside a centered `Box`), never a start-stuck block beside a centered heading. Heading, lead and actions share one alignment |
| **Columns follow the context, then the size** | The screen kind decides whether there are columns at all; the size class only decides how many. Items the user reads top to bottom or compares in order (a live list) are ONE column at every size. Items that stand alone (tiles, per-item results) use columns from `medium`. Never a column count chosen from the width alone |
| **Unbounded text is bounded** | Command output, a log, a diff or any text of unknown length sits in its own region of at most `Dimens.outputMax` with its own vertical scroll (monospace, selectable, long lines wrap or scroll sideways), and an action opens it full screen. A card never grows with its output, so one long result never pushes the other cards away |
| **Nothing clips or overlaps** | A grid or pane child never exceeds its cell (`Modifier.fillMaxWidth()` inside the cell, `weight` for siblings); a table or code block scrolls inside its own container; a wide screen never shows one small box in the middle of a full-width card |
| **Bars never hide content** | A persistent banner (offline, update), a bottom bar and a snackbar host are the `Scaffold`'s `bottomBar` and `snackbarHost`, and the content uses the `innerPadding`, so the last item is readable at the end of the scroll |
| **Tablets and foldables** | A fold, a window resize or a multi-window change recomposes into the layout of the new size class without losing state ("State Persistence Across Interruptions") |

## Forms, fields and filters

**A form is sized by what it is for: a sign-in form is a small card on a tablet, an editor uses the room.** Every field has a visible label (`label` of the text field or a text above it; a placeholder is an example, never the only label), `Modifier.semantics { … }` content for TalkBack, one primary action last and aligned with the fields, and help text below it, replaced by the error text on an invalid value (`isError = true`).

| Field | Compose | Views |
|-------|---------|-------|
| **Search** | `SearchBar` or a `TextField` with `KeyboardOptions(imeAction = ImeAction.Search)`; a visible search action; the placeholder is an example | `android:inputType="text"`, `android:imeOptions="actionSearch"` |
| **Username** | `KeyboardType.Text`, `autoCorrectEnabled = false`, `KeyboardCapitalization.None`, `contentType = ContentType.Username` | `android:autofillHints="username"`, `textNoSuggestions` |
| **Password** | `KeyboardType.Password`, `contentType = ContentType.Password` to sign in or `NewPassword` to set or change (the confirm field too); a show-and-hide trailing icon with a content description; paste is never blocked | `android:inputType="textPassword"`, `autofillHints` `password` or `newPassword` |
| **E-mail** | `KeyboardType.Email`, `contentType = ContentType.EmailAddress` | `textEmailAddress`, `autofillHints="emailAddress"` |
| **One-time code** | `KeyboardType.NumberPassword`, `contentType = ContentType.SmsOtpCode`, a fixed short width and monospace | `number`, `autofillHints="smsOTPCode"` |
| **Number, port, count** | `KeyboardType.Number`, a short fixed width | `numberDecimal` or `number` |
| **Long text, code, content** | Multi-line, the main pane's full width, minimum lines set by intent | `textMultiLine` |

| Filter rule | Detail |
|-------------|--------|
| **One filter surface per list** | A search bar plus a row of `FilterChip`s for the common filters and a sort menu; from `medium` it is one toolbar row (the chips wrap onto a second line), at `compact` the filters open in a `ModalBottomSheet` from one "Filters" button that shows how many are active |
| **Every field is labeled** | No row of unlabeled dropdowns; each filter control has its label or chip text and a content description |
| **State survives** | The query, filters and sort live in `SavedStateHandle`, survive rotation and process death, and Reset restores the defaults |
| **Active filters** | Shown as removable input chips above the results; the result count is a live region (`liveRegion = Polite`) |
| **Pickers** | A picker (a category row, a segmented choice) is a `SingleChoiceSegmentedButtonRow` or a group of selectable chips of one size; selected, pressed and focused are three different looks (selected is filled, never only an outline) |

## Cards, switches, buttons and text

| Rule | Detail |
|------|--------|
| **Cards** | A self-contained block is a `Card` or `OutlinedCard` with a header row: the title (translated, human text) takes the remaining width and ONE trailing action group sits at the end, at the same position in every card of a grid. A collapsible card expands with `AnimatedVisibility` and shows the state with an icon; its open or closed state is UI-local and is kept with `rememberSaveable` (it survives rotation and process death), never in preferences, backup or sync |
| **A choice to turn something on or off is a switch** | A settings screen lists items as `ListItem` rows with a trailing `Switch` (the whole row is `toggleable`, at least 48 dp tall); the switch is never behind an overflow menu or a long press. A live preview is separate and optional |
| **Five button roles, nothing else** | Primary (`Button`), secondary (`FilledTonalButton` or `OutlinedButton`), danger (`Button` with the error colors), ghost (`TextButton`) and icon (`IconButton`). No success, warning, info or per-feature button color. One primary per screen |
| **Danger means destructive** | Delete, remove, revoke, discard, reset all data. Clear, Cancel, Close, Undo and "reset this form" are secondary or ghost |
| **Keys are buttons** | A key pad, a stepper or a segmented control is built from the roles above in a grid of equal cells; it never has its own shape or color |
| **A read-only value is labeled** | A computed value, a counter or a result is a read-only `OutlinedTextField` or a labeled `Text` row with `liveRegion = Polite`, the height of a control; an empty value shows an em dash, never a dimmed `0` or a placeholder |
| **No key-shaped text** | A visible string, a `contentDescription` or a tooltip never shows a resource name, a translation key (`widgets.clock`), `null`, `undefined`, `NaN` or an unfilled placeholder (`%s`, `%1$d`, `{name}`). A literal value that stays untranslated (a host name, file name, protocol name or URL) is allowed and carries the test tag `literal`. Every string is `stringResource`; `MissingTranslation`, `ExtraTranslation` and `HardcodedText` are lint errors in `make check` |
| **Icon-only controls are named** | Every `IconButton` has a `contentDescription` and a tooltip (`TooltipBox`); two controls on a screen never share a name unless each names its item ("Delete {item}") |

### Views toolkit equivalents

**An app with `ui_toolkit: views` meets every rule of the three sections above with the constructs below, so no rule is Compose-only.**

| Rule | Views construct |
|------|-----------------|
| Size class | Resource qualifiers on the available width, the same thresholds: `w600dp`, `w840dp`, `w1200dp`. A value that changes with size is an `<integer>` or `<dimen>` in `values-w600dp/`, `values-w840dp/`, `values-w1200dp/`; a layout is split into `layout-w*dp/` only when its structure differs. The size is never read from `displayMetrics` in code |
| Content width | One reusable scroll container (`RecyclerView`, `NestedScrollView`) with a `contentWidth` attribute set to a `@dimen/content_*` token; it centers its content and gives every child one width and one start edge |
| Columns | `GridLayoutManager` whose span count is an `@integer` resource per qualifier, never a literal span. A live list uses `LinearLayoutManager` at every size |
| List and detail, editor and options | `SlidingPaneLayout`, two panes from `expanded` |
| Preference categories | `PreferenceHeaderFragmentCompat` (or a `SlidingPaneLayout` with the category list in the start pane) from `expanded`; below it, the category list then the page, with the back stack |
| Filters | A `BottomSheetDialogFragment` at `compact`; a toolbar row of `Chip`s from `medium` (a `layout-w600dp/` variant of the same ids) |
| Bars | `CoordinatorLayout` with `appbar_scrolling_view_behavior`; the list is `clipToPadding="false"` with bottom padding for the banner and the FAB |
| Bounded output | A `ConstraintLayout` child with `layout_constrainedHeight="true"` and `layout_constraintHeight_max="@dimen/output_max"` around a `NestedScrollView`, never `android:maxHeight` (`RecyclerView` and `ScrollView` ignore it) |
| Cards and switch rows | `MaterialCardView` with one trailing action group; `MaterialSwitch` or `SwitchPreferenceCompat` rows at least 48 dp tall |
| State | `ViewModel` with `SavedStateHandle` for query, filters and sort; `onSaveInstanceState` for collapse state |
| Segmented picker | `MaterialButtonToggleGroup` with `singleSelection="true"` (or a `ChipGroup` with `singleSelection` of one size); selected is filled, never only an outline |
| Five button roles | `MaterialButton` styles: primary `Widget.Material3.Button`, secondary `Widget.Material3.Button.TonalButton` or `Widget.Material3.Button.OutlinedButton`, danger a button with a theme overlay that sets the error colors, ghost `Widget.Material3.Button.TextButton`, icon `Widget.Material3.Button.IconButton`; no other style or per-feature color |
| Labeled read-only value | A `TextInputLayout` with a non-editable `TextInputEditText` (`android:focusable="false"`, `android:cursorVisible="false"`), or a labeled `TextView`, with `android:accessibilityLiveRegion="polite"` |
| Icon-only tooltip | `TooltipCompat.setTooltipText(view, text)` together with `android:contentDescription` |
| Filter result count | A `TextView` with `android:accessibilityLiveRegion="polite"` |
| Every string is a resource, with the `literal` tag | `android:text="@string/..."` or `getString`, the `HardcodedText` lint as in Compose; an untranslated literal value (host name, file name, protocol name, URL) carries `android:tag="literal"`, which the tests read with `findViewWithTag` |

**Tests (instrumented or Robolectric, part of "Spec-Driven Tests"):** a `views` app runs the same assertions as below on the inflated view hierarchy (a view tagged `literal` is exempt from the key-shape assertion), with `@Config(qualifiers = "w360dp-h800dp")`, `w700dp`, `w900dp` and `w1280dp`, each also with `+night`, a right-to-left language and `fontScale` 2.0 (bounds inside the parent and the window, no overlap, 48 dp targets, a content description on every icon-only view, equal end edges of the card actions of one grid, a switch row per setting, one column for a live list, an output region no taller than `output_max`).

**Tests (instrumented or Robolectric Compose tests, part of "Spec-Driven Tests"):** each screen kind is rendered at `compact`, `medium`, `expanded` and `large` widths, in dark and light, in a right-to-left locale and at font scale 2.0, and the test asserts: no node's bounds extend past its parent or the window; no two text or interactive nodes overlap; every interactive node is at least 48 dp; no semantics text matches a key shape or the placeholder words above (a literal host name, file name, protocol name or URL, which may contain dots, is exempt: it carries the test tag `literal`); every icon-only node has a content description; the card action groups of one grid share an end edge; a settings screen has a `Switch` row per item; a live list is one column at every width; an output region is no taller than `Dimens.outputMax`. A unit test asserts every foreground and background pair of the theme at 4.5:1 (text) and 3:1 (control borders, icons), in both themes, with a WCAG contrast helper.

## Form factors

- Default: `form_factors: phone` (covers tablets/foldables via responsive layout).
- Additional targets declared in IDEA.md: `wear` · `tv` · `auto` · `widget`.
- `wear` and `tv` get their own Gradle modules (PART 0 → Identity); `auto` and `widget` live in the app module unless IDEA.md declares otherwise. Differences: wear (min SDK 26+, rotary/ambient input), tv (leanback/D-pad navigation, no touch assumption), auto (templated UI only), widget (Glance for compose apps, RemoteViews for views apps).
- Never gate the phone app's features on a companion factor being installed.

## Content & Feedback States

- **No placeholder content** — every screen ships with real, functional content; no "Coming soon" screens, and no empty state without a meaningful message plus a clear next action.
- **Every state handled** — loading, empty, error, and success each get a distinct, informative UI; a bare spinner or a blank screen is never the final state for an error.
- **Feedback for every action** — button press, form submit, background work request: the user always sees something changed (loading indicator, `Snackbar`, state transition) — no silent no-ops.
- **Submit actions run once** — a button that saves, sends, signs in or starts work is tappable once: from the first tap until the work finishes it is disabled and shows progress (a `CircularProgressIndicator` in the button or its label switching to "Saving…"), and the ViewModel ignores a repeat while the first is in flight, so a double tap never runs the action twice; after an error it is enabled again for a retry.

## Dynamic Interaction

- **Gestures** — swipe-to-dismiss (`SwipeToDismissBox`), pull-to-refresh (`PullToRefreshBox`), swipe actions on list rows; every gesture ships with a visible non-gesture equivalent (button/menu item) — never gesture-only.
- **Haptics** — `HapticFeedback`/`View.performHapticFeedback()` on confirm, delete, and drag-reorder; respect the system haptics toggle, never force-vibrate when the user has disabled it.
- **Animations & Transitions** — Compose `animate*AsState`/`AnimatedVisibility`/shared-element transitions for navigation; respect the "Remove animations" accessibility setting (`Settings.Global.ANIMATOR_DURATION_SCALE == 0`) by skipping or shortening animations.
- **Custom Keyboards & Input Extensions** — standard `IME`/`KeyboardOptions` only unless IDEA.md declares a custom input method; never intercept system keyboard shortcuts.
- **Dynamic Layout Adaptation** — `WindowSizeClass` breakpoints drive layout (list-detail on expanded width, single-pane on compact) — the same rule as Form factors above, applied at the composable level, not only the module level.
- **Scroll Behavior** — `TopAppBarScrollBehavior` for collapsing headers; `LazyListState`/`rememberSaveable` to restore scroll position across navigation and process death.
- **Context Menus & Drag-and-Drop** — long-press `ContextMenu`/`DropdownMenu` for secondary actions; drag handles for reorderable lists; always keep a non-drag reorder path (move up/down menu items) for accessibility.
- **State Persistence Across Interruptions** — `rememberSaveable` for UI-local state, `SavedStateHandle` in ViewModels for process death; never lose in-progress form input to a rotation or a backgrounding.
- **Focus Management** — logical focus order via `Modifier.focusOrder`/`focusRequester`; focus returns to a sensible target after a dialog/sheet closes, never left on a now-gone element.
- **Toast / Snackbar / Banner** — transient confirmations via `SnackbarHost` (compose) or `Snackbar` (views); reserve `Toast` for fire-and-forget system-level messages only; persistent or actionable warnings use an in-layout banner, not a toast.
- **Bottom Sheets & Modal Presentation** — `ModalBottomSheet` for secondary flows that shouldn't lose the underlying screen's context; a full-screen `Dialog`/navigation destination for anything requiring undivided attention.
- **Popovers & Tooltips** — `PlainTooltip`/`RichTooltip` for supplementary info only; never for content required to complete the primary task.
- **Selection Mode & Multi-select** — contextual action mode (top app bar swaps to selection count + actions) on long-press; selection state visible for every item in selection mode, not just the interacted one.
- **Undo & Redo** — destructive-but-reversible actions (delete, archive) surface a `Snackbar` with an `Undo` action before the change is finalized; reserve a confirmation dialog for genuinely irreversible actions only.
- **Offline & Network-aware UI** — see PART 9 "Offline-first"; connectivity state surfaces as a persistent, non-blocking banner, never a modal dialog.
- **Pointer & Hover Adaptation** — Chromebook/tablet-with-mouse and stylus hover states (`PointerIcon`, hover elevation) enhance but never gate functionality that must also work via touch.
- **Voice Input** — `SpeechRecognizer`/`RecognizerIntent` as an alternative input method for text fields where declared in IDEA.md; never the only way to enter required data.
- **Stylus & Pen Input** — low-latency ink via stylus `MotionEvent` data where the app supports drawing/annotation; pressure/tilt are enhancements, never required for basic use.
- **Biometric Authentication Overlay** — `BiometricPrompt` for app-lock/sensitive-action gating; always ship a device-credential (PIN/pattern/password) fallback — biometric-only lockout is never acceptable.
- **Views equivalents (`ui_toolkit: views`)** — the Compose names above map to: swipe-to-dismiss and drag reorder `ItemTouchHelper`; pull-to-refresh `SwipeRefreshLayout`; collapsing headers `AppBarLayout` with `CollapsingToolbarLayout` and its `scroll` flags; scroll position and UI-local state `onSaveInstanceState` (with `SavedStateHandle` in the `ViewModel`) in place of `rememberSaveable`. Every rule of this section applies unchanged with the Views construct.

---

# PART 8: NOTIFICATIONS, SERVICES, BACKGROUND WORK

Apply only the sections the IDEA.md `### Applicability` matrix declares (`notifications: yes`, `background_work: yes`, `media: yes`); an app with none skips this PART.

## Channels

- All channels created in one `NotificationHelper` at app start — no component creates private channels.
- Channel IDs are versioned (`{purpose}_v1`) — importance can't be changed after creation; a behavior change means a new versioned channel.
- Per-category user toggles in settings; a master switch.
- Android 7+ grouping: related per-entity notifications share a group key with a maintained summary notification.

## Foreground services

- Only when genuinely required (live connections, active transfers, playback); correct `foregroundServiceType`; `START_NOT_STICKY` unless resurrection is a feature — i.e. `START_STICKY` is used only when losing the service to a system kill must resume the same ongoing work with no user data loss (e.g. an active call/tracking session), and that choice plus its resumption behavior is documented in IDEA.md; the default for everything else is `START_NOT_STICKY`.
- Declared type must match the actual work — each type is justified in IDEA.md:

| `foregroundServiceType` | Use case | Notes |
|---|---|---|
| `dataSync` | Active transfers, live connections | Auto-stop after last unit of work |
| `mediaPlayback` | Audio/video playback | Media3 ExoPlayer + `MediaSessionService`; media-style notification driven by the session — never a hand-built one |
| `location` | Active tracking the user started | Visible indicator; stop control always present |
| `camera` / `microphone` | Active capture | While-in-use permission rules apply |
| `mediaProjection` | Screen capture/recording (session/screen recorders) | Android 14+ requires this declared type + `FOREGROUND_SERVICE_MEDIA_PROJECTION`; per-session `MediaProjectionManager` consent dialog, never persisted/skipped, re-shown every time capture starts. Plain AOSP `MediaProjection` API — no Play Services dependency, no F-Droid anti-feature |
| `phoneCall` | Active VoIP/SIP call (VoIP/calling-class apps) | Telecom framework, self-managed `ConnectionService` + `MANAGE_OWN_CALLS`; system call-style UI (incoming/ongoing) instead of a hand-built notification. Plain AOSP Telecom API — no Play Services dependency, no F-Droid anti-feature |
- Auto-stop within a 30-second grace period after the last unit of work completes (`stopSelf()` from a `Handler.postDelayed`/`WorkManager` one-shot check) — a new unit of work arriving within that window cancels the pending stop; document a different value in IDEA.md only when the use case genuinely needs one.
- Every ongoing notification carries a direct action (stop/disconnect/cancel) — confirmation via a transparent dialog activity if destructive.

## Background work

- WorkManager for deferrable/periodic work; constraints declared (network, battery); a boot receiver reschedules periodic work.
- Respect battery saver: user-visible toggle for "run in battery saver" on monitoring-style workers.
- Exported automation surfaces (Tasker-style intents), if offered: explicit allowlist of actions, optional require-unlock, per-action logging.

---

# PART 9: NETWORK & CONNECTIVITY

Include only if the IDEA.md `### Applicability` matrix declares `network: yes`.

## HTTP client

- **One client for the whole app** — OkHttp (+ Retrofit for typed APIs) or Ktor Client; pick once, record in IDEA.md, never mix.
- Single configured instance (DI container, PART 2); no ad-hoc `URL.openConnection()` anywhere.
- Explicit connect/read/write timeouts — never library defaults.
- User-Agent: `{project_name}/{version}`, where `{version}` is `BuildConfig.VERSION_NAME`.

## TLS & trust

- TLS trust per PART 6: TOFU with explicit user confirmation on change; never trust-all.
- Cleartext traffic forbidden: `networkSecurityConfig` with `cleartextTrafficPermitted="false"`; a per-host dev exception is debug-variant only.
- **Local-network-class exception:** when the app's *core, declared feature* is discovering or managing devices on the local network — an SMB/DLNA/UPnP browser, a printer or IoT device manager, a local NAS client, a network scanner — the peers it must reach often speak plaintext protocols with no TLS option at all, which TOFU (for unverified-but-present certs) doesn't help with. For that class of app, scope the `networkSecurityConfig` cleartext exception to private/link-local IP ranges only (RFC 1918 + link-local, never a wildcard, never a public-internet domain) and document the specific ranges/protocols in IDEA.md; internet-facing traffic from the same app still goes through the TLS/TOFU path above unchanged.
- Certificate pinning is optional and per-host, with a documented rotation plan (backup pin) — never pin without one.
- The app uses the platform's own TLS stack with its default key-exchange groups and cipher suites, so the post-quantum hybrid key exchange arrives with the platform: the app never restricts named groups or cipher suites, and a pin is a hash of the certificate's public key with a backup pin, never a fixed algorithm.

## Offline-first

- The local store (PART 5) is the source of truth for user-visible data; network refreshes it — screens render from the DB, not from responses.
- HTTP caching (ETag/Cache-Control) enabled on the client for read-only endpoints.
- Failed writes queue for retry (WorkManager, PART 8) rather than erroring into data loss.

## Connectivity & threading

- Connectivity state via `ConnectivityManager.NetworkCallback` exposed as `StateFlow` — never polling.
- All network calls are `suspend` on `Dispatchers.IO`; never on Main (PART 0 threading discipline).
- Every network error surfaces through the PART 2 error surfaces with a retry path; no raw exceptions to the user.
- **Server-monitoring-class exception:** "never polling" above governs *connectivity-state detection* (is a network available right now) — it does not ban an app's own scheduled data polling. A server-monitoring app whose core feature is periodically checking remote endpoints implements that schedule as WorkManager periodic work or a `dataSync` foreground service (PART 8), never a manual busy-loop, and two needs follow directly from that core feature, both opt-in and off by default:
  - Requesting `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` so Doze/App Standby doesn't silently stretch the schedule past what the user configured — rationale screen before the settings intent, exactly like any other permission (PART 2); when the user declines, the in-app schedule UI is honest that Doze still governs the actual interval.
  - Holding a `PARTIAL_WAKE_LOCK` / `WifiManager.WifiLock` scoped to a single active poll cycle only — acquired immediately before and released immediately after that cycle, with a safety timeout, and only from within the foreground service doing the polling (PART 8) — never a lock held for the app's lifetime or acquired from a background component with no matching foreground service.

## VPN & firewall apps (optional)

- **VPN/firewall-class exception:** apps whose core, declared feature is intercepting or filtering the device's own traffic (VPN clients, DNS-over-HTTPS/ad-blocking firewalls, per-app traffic monitors) request `BIND_VPN_SERVICE` via `VpnService.prepare()` — a user-confirmed system dialog, not the runtime-permission flow in PART 2. `VpnService` runs as its own foreground service (`dataSync` type, PART 8) with the always-on system notification Android itself supplies for active VPNs — never suppress, hide, or replace that notification with a custom one. Point the user at the OS "Always-on VPN" / "Block connections without VPN" settings instead of reimplementing a kill-switch. A local loopback proxy (e.g. for DNS filtering) binds `127.0.0.1` only, never a routable address. Plain AOSP `VpnService` API, no Play Services tie, no F-Droid anti-feature — unlike bundling a proprietary VPN SDK, which would be.

---

# PART 10: BACKUP, RESTORE & SYNC

Include only if the IDEA.md `### Applicability` matrix declares `backup_sync: yes`.

## Backup/export

- Format: ZIP with `manifest.json` (format version, app version, timestamp, content list) + one JSON per data domain.
- Secrets in a separate `secrets.json`, included only with explicit user choice, encrypted per PART 6.
- Restore path validates the manifest first (`validateBackup(uri)`), accepts only the current format version (any other is refused with a message naming both, "No Migrations"), and reports per-domain restored counts.
- Runtime-only tables are excluded (PART 5).
- Export uses `ACTION_CREATE_DOCUMENT`; import uses `ACTION_OPEN_DOCUMENT` — both native SAF pickers, so the user chooses the destination/source path and filename. Never a hardcoded save location and never a custom in-app file browser as the only path — the same "user/OS owns the path, app only produces or consumes the file" principle as the web templates' Import/Export UI Convention.
- **File-manager-class exception:** for the file-manager-class app defined in "Runtime permissions" (PART 2) and "Files" (PART 5), the app's own in-app path picker — the same one it already ships as its core feature, backed by `MANAGE_EXTERNAL_STORAGE` — is an equally valid destination/source for backup export/import, not just the SAF picker. The "user/OS owns the path" principle still holds: the user still explicitly chooses the path each time, through the app's own browsing UI instead of the system one, rather than a hardcoded location.

## SAF-based device sync (optional)

- Transport: user-picked SAF folder (any cloud provider's documents tree) — no vendor SDKs.
- Wire format: versioned, AES-GCM-encrypted package keyed from a user sync password.
- Merge: 3-way (base/local/remote) with per-item conflict records surfaced to a resolution UI — never silent last-write-wins for user-authored data.
- A `SyncDataCollector`/`SyncDataApplier` pair defines the sync surface explicitly; a coverage matrix in IDEA.md documents what syncs, what doesn't, and why. **New entity checklist:** decide sync inclusion, update collector + applier + matrix in the same commit.
- Debounced sync-on-change observer + periodic WorkManager job.

---

# PART 11: TESTING & EMULATORS

## Test layers

| Layer | Location | Runs |
|---|---|---|
| Unit (JVM) | `app/src/test/` | every `make check` — and therefore every commit and every CI run |
| Instrumented/UI | `app/src/androidTest/` | on an emulator/device when reachable; in release CI only when the runner provides an emulator |
| Schema tests | `app/src/test/` (JVM, Robolectric) + committed schemas | every `make check`, so every Room version bump is proven by the gate; an instrumented copy in `app/src/androidTest/` is optional |

- New behavior ships with a test that fails before and passes after.
- Timestamp and Unix-time conversion tests use 64-bit values and cover epoch seconds `2147483647`, `2147483648`, `2208988800`, and `253402207200`; parsing, formatting, and serialization must preserve each value. These JVM unit tests run in the normal `make check` gate.
- Additive Room migrations are tested with `MigrationTestHelper` against the committed schema JSON, on the JVM under Robolectric in `app/src/test/` (the committed schema directory is a test asset source), so the device-free `make check` gate runs them; they need no emulator. The reset has tests for off, on, an interrupted wipe and the kept directories.
- Instrumented tests are **required** — not best-effort — before tagging a release and for changes touching crypto, storage, transport, or exported components whenever an emulator/device is reachable (PART 1 commit workflow).

## Spec-Driven Tests (What the Tests Must Catch)

**Tests are written from this spec, so every violation of the spec fails a test.** "The tests pass" must mean "the project does what the spec says".

| Spec element | Required test |
|--------------|---------------|
| Ordered sequence (startup and shutdown, first-run steps, the reset) | Assert the order, not only the end state. Example: the spec orders the reset check before the first screen reads the database; a start that reads first fails the test. A unit test records the named steps with fakes; the integration or instrumented test confirms the real result |
| Checklist item (`□`, `- [ ]`) that describes observable behavior | One test per item that fails when the item is violated; an item no test can observe (wording, documentation) is checked in review |
| MUST / NEVER rule | A positive and a negative test (a POST-only action rejects any other method; a value that must never be logged never appears in the log) |
| Defined error, status, exit code or message | A test that triggers it and asserts the exact code and message |
| Default value and limit | A zero-config test asserting the default, and tests at, below and above each limit |
| Every UI state (loading, empty, error, success, disabled, degraded) | A test that puts the app in that state and asserts what the user sees |
| Layout by size class, forms, text and names | The tests of "Cards, switches, buttons and text": every screen kind at `compact`, `medium`, `expanded` and `large`, dark and light, right-to-left, font scale 2.0 |

- Each test is named after the spec rule it proves (for example `startup_checksResetBeforeFirstScreen`), so a failure points at the rule
- Ordered steps are observable: the code runs an ordered sequence through named steps that a unit test can record, never one opaque function
- A spec rule that cannot be tested as written is a spec defect: record it in `TODO.AI.md`; never guess
- A failing test is fixed by fixing the code; a test is never skipped, deleted or loosened to make a change pass

## Emulator management

A `scripts/android-emulator.sh` helper manages headless test emulators:
- One AVD per (type, size); one running emulator at a time.
- Subcommands `start` / `stop` / `delete` / `clean` / `list`; types `phone` / `tablet` / `fold` / `tv` / `wear` / `auto`, optional `small` / `large`.
- Pin `-port` and address the instance as `adb -s emulator-{port}` so boot-waits can't attach to a stale instance.
- Auto-install missing SDK pieces via `sdkmanager` **inside the container/emulator host**, never the dev host.

## Device-less discipline

adb/USB is assumed unavailable (PART 0). UI verification without a device = emulator screenshots; downscale large screenshots before reading them (Android captures are 1080×2400+).

---

# PART 12: CI/CD WORKFLOWS

Provider-specific file locations and syntax: the matching `*_conventions.md` global memory file. Gates below apply on every provider.

## Workflow set

Every project targets all five CI/CD providers — same gates, different syntax, zero vendor lock-in. No `build-toolchain.yml` equivalent on any provider by default (`casjaysdev/android:latest` is maintained externally, see above).

| Provider | Workflow location | Syntax / runner |
|----------|------------------|-----------------|
| GitHub | `.github/workflows/*.yml` | GitHub Actions |
| GitLab | `.gitlab-ci.yml` (stages: build, test, security, release; the `devel`, `beta` and `release` channel jobs sit in the `release` stage, each with rules for its own trigger) | GitLab CI |
| Gitea | `.gitea/workflows/*.yml` | GitHub Actions (act runner) |
| Forgejo | `.forgejo/workflows/*.yml` | GitHub Actions (act runner) |
| Jenkins | `Jenkinsfile` (Build / Test / Security stages run sequentially because they share project-scoped build and Gradle cache paths, then the channel stage Devel / Beta / Release, chosen by `when`) | Declarative Pipeline |

**Run history cleanup:** After a successful run, the AI has standing permission to delete every older completed failed run and its logs for the same workflow and ref, without asking. If no successful run exists for that workflow/ref, retain failures for diagnosis. Preserve running and successful runs, tags, releases and published artifacts. The provider is the one `git remote get-url origin` names (GitHub, Gitea, Forgejo, GitLab and so on); use existing authenticated access to it only; never add credentials, secrets or permissions. Artifact retention remains separate.

**Container-written files:** A CI step or script that mounts a host directory into a container leaves it removable by the user that cleans it: the container runs as that user (`--user "$(id -u):$(id -g)"`), or, when it must run as root or the service account, it removes or `chown`s the files back from inside a container before it exits (in the cleanup trap). A cleanup that cannot delete is a defect, never hidden with `|| true`.

**Scripts CI calls:** A script that both a developer and CI run starts a toolchain container only when it is not already in one: inside a container (`/.dockerenv`, `/run/.containerenv` or `$container`) that has the tool on `PATH` it runs the tool directly, because a job container has no Docker client or daemon. A tool found on a bare host or runner never counts. A job that must start containers (image build, image scan, database compatibility) runs on the host runner with no `container:`.

| Gate | GitHub | GitLab | Gitea / Forgejo | Jenkins | Trigger | Job |
|---|---|---|---|---|---|---|
| CI | `ci.yml` | `build` + `test` stages | `ci.yml` | `Build` + `Test` stages | push + PR to main + `workflow_dispatch` | the `make check` tasks as explicit Gradle commands (compile, ktlint/detekt lint, JVM unit tests) plus structure validation |
| Security | `security.yml` | `security` stage | `security.yml` | `Security` stage | push + PR + weekly cron + `workflow_dispatch` | secret scan, workflow policy (SHA pins), OWASP DependencyCheck (only when `NVD_API_KEY` is set) |
| Devel | `devel.yml` | `devel` job (schedule + push rules) | `devel.yml` | `Devel` stage (schedule + push) | daily schedule + push to main + `workflow_dispatch` | canonical release flow (PART 13) on the `devel` variant → rolling `devel` prerelease |
| Beta | `beta.yml` | `beta` job (tag rule) | `beta.yml` | `Beta` stage (tag) | push of a `-beta` tag (`YYYYMMDDHHMMSS-beta`, or `MAJOR.MINOR.PATCH-beta` with an optional leading `v` or `V`; created by the maintainer, there is no beta branch) + `workflow_dispatch` to re-run an existing tag | canonical release flow (PART 13) on the `release` variant; the release is the pushed tag → prerelease |
| Release | `release.yml` | `release` job (tag rule) | `release.yml` | `Release` stage (tag) | tag push (a stable tag, `MAJOR.MINOR.PATCH` with or without a leading `v` or `V`, never a `-beta` tag) + `workflow_dispatch` | JVM unit tests + DependencyCheck (only when `NVD_API_KEY` is set; instrumented tests only when the runner provides an emulator) → canonical release flow (PART 13) on the `release` variant (+ `assembleFdroidRelease` smoke build if F-Droid flavor exists; + `bundleRelease` AAB only if `store_targets` includes `play`) → provider release |

**Container-job user rule:** every GitHub Actions-syntax `container:` job (e.g. `container: image: casjaysdev/android:latest`) MUST set `options: "--user 0:0"`. The runner (and actions/checkout's post-job cleanup) execs into the job container — e.g. `cat /etc/*release` for OS diagnostics — as a user the image's `/etc/passwd` may not define, which fails or flakes the job after all real work already passed. Numeric `0:0` needs no `/etc/passwd` lookup, so it is immune regardless of the image's user table.

Creation order: security-only workflows first, `ci.yml` and the channel workflows (`release.yml`, `beta.yml`, `devel.yml`) last; every staged workflow passes `act --list -W {file}` before commit (GitHub Actions-syntax providers only — GitLab and Jenkins have no `act` equivalent, validate those with their own native lint: `gitlab-ci-lint` / Jenkins `Pipeline Linter`).

## Rules

In GitHub Actions, Gitea Actions and Forgejo Actions, pass every `github.*` value used by a `run:` script through that step's `env:` map and use the shell variable. Never interpolate a context expression directly into shell text. Provider expressions in YAML fields such as `if:`, `with:` and `env:` remain valid.

- All build, test, lint and release jobs run in `casjaysdev/android:latest` (or the project-declared image) — **no inline tool install** (`sdkmanager`, `apt-get`, `curl | sh` in steps). The secret-scan job is the one host-runner job (it needs the host Docker daemon).
- Third-party actions pinned to full commit SHAs, never tags.
- Signing keystore decoded from a `KEYSTORE_BASE64` secret at job time — never committed.
- Gradle cache, the same contract on every provider: the cached directory is the Gradle cache (`GRADLE_USER_HOME`), and the key changes when a Gradle build file or the wrapper version changes

| Provider | Key and cache |
|----------|---------------|
| GitHub, Gitea, Forgejo | cache action keyed on `hashFiles('**/*.gradle*', '**/gradle-wrapper.properties')` |
| GitLab | `cache:key:files` with the patterns `**/*.gradle*` and `**/gradle-wrapper.properties`, the same inputs as the other providers (it takes wildcard patterns, two by default). GitLab caches only paths inside the project, so there `GRADLE_USER_HOME` is `$CI_PROJECT_DIR/.gradle-cache` (gitignored): the one exception to "no caches in the checkout", on a disposable runner checkout |
| Jenkins | no cache step: `GRADLE_USER_HOME` is the stable directory under `$PROJECT_TMP_DIR` on the agent and stays between builds; Gradle validates its own entries |
- TruffleHog secret scan on every push and PR: a host-runner job (no `container:`), SHA-pinned, with `fetch-depth: 0`. Range scans (PR `base.sha` to `head.sha`; push `event.before` to `event.after`) fail on `verified` and `unknown` results; a new-branch push (`before` all zeros) or manual run scans the full history and fails on `verified` only. `base` is never `default_branch` (after a push it equals HEAD and the scan is skipped). Always pass `--exclude-paths=.github/trufflehog-exclude.txt` (same path on every provider; one regex per line, no comments); it lists only non-production files: `^AI\.md$`, `^gradle/verification-metadata\.xml$` when dependency verification is on, and the fixtures directory `(^|/)app/src/test/resources/fixtures/` only when the project has one; adding a path needs a reason in the commit message. Documentation examples never hold a credential-shaped string (connection strings use `{user}:{password}` placeholders); fixture values are obviously fake, and a test that needs a credential-shaped string builds it at run time; a reviewed true false positive is allowlisted with truffleHog's inline `trufflehog:ignore` comment. GitLab and Jenkins run the same contract in Docker: `trufflehog git file://. --since-commit HEAD~1 --results=verified,unknown --exclude-paths=.github/trufflehog-exclude.txt --fail` for a range, `trufflehog git file://. --results=verified --exclude-paths=.github/trufflehog-exclude.txt --fail` for the full history.
- Public repos ship `.github/SECURITY.md`: supported versions, private vulnerability reporting as the primary channel (never a public issue tracker), and the disclosure timeline. `CODEOWNERS` lists explicit owners for workflows, signing/release files, and crypto/Keystore code.
- **DependencyCheck needs an NVD API key and is skipped without one.** The NVD feed is only usable with a key (https://nvd.nist.gov/developers/request-an-api-key); unauthenticated lookups are throttled until the scan fails, so a missing key is a setup gap, not a vulnerability finding. The key is read from the `NVD_API_KEY` environment variable (a repo/CI secret on every provider), never hardcoded. When it is unset or empty: the Gradle `dependencyCheck` extension does not register the key and the aggregate task is disabled (`onlyIf { System.getenv('NVD_API_KEY') }`), the CI step prints one `DependencyCheck skipped: NVD_API_KEY is not set` line and exits `0`, and the job is not marked failed. The check is a shell test inside the step (provider `if:` expressions cannot read a secret directly), so all five provider workflows behave the same. When the key is set the check runs normally.
- OWASP DependencyCheck in `release.yml` and in the weekly `security.yml` run (when the key is set); CVSS ≥ 7.0 fails; suppressions live in `.github/dependency-check-suppressions.xml` (shared by every provider's workflow) with a reason comment per entry — never a root-level `config/` directory, which is globally forbidden.
- Custom security greps (e.g. hardcoded-password patterns) maintain their exclusion list in the workflow with a documented reason per exclusion — never delete an exclusion without checking why it exists.
- Release-managing jobs that run inside the toolchain container (the `devel.yml` rolling delete + recreate, asset uploads) use the provider CLI the image ships (`gh` for GitHub; for GitLab, Gitea and Forgejo the provider's REST API via `curl`, or `glab`/`tea` once the image ships them) — never inline-installed in a step.
- Renovate for dependency updates — never Dependabot.
- **Workflow permissions:** `contents: read` at the workflow level as the baseline; `contents: write`, `id-token: write` and `attestations: write` only on the job that publishes the release, never workflow-wide.
- **Concurrency:** every push, PR and branch workflow (`ci.yml`, `devel.yml`) declares `concurrency: { group: ${{ github.workflow }}-${{ github.ref }}, cancel-in-progress: true }`. `release.yml` and `beta.yml` use a per-tag group (`release-${{ github.ref }}`) with `cancel-in-progress: true`: a newer run of the same tag cancels the older one, and a different tag never cancels another.
- **Artifact retention:** every `actions/upload-artifact` step sets `retention-days: 7` or shorter.
- **No Makefile in CI:** workflow steps run explicit commands (Gradle tasks inside the toolchain image) with all environment variables inlined — never `make {target}`. The Makefile is for local convenience only, so CI cannot drift with it.
- **Portability:** no hardcoded org, project name, official site or registry in any workflow; use the provider's variable for the org (`${{ github.repository_owner }}` and equivalents). The project name is never taken from the repository name (an Android repository is often just `android`) and never left as a spec placeholder: the workflow derives it at runtime from the staged APK names (`{project_name}-android-universal.apk`, PART 4 naming), so a fork works without edits.
- **Generated text is fully expanded:** every release name, description, asset name and link a workflow generates contains real values, never a literal `${VAR}`, `${{ … }}` or `{project_name}`. GitHub, Gitea and Forgejo YAML values use `${{ env.X }}`; GitLab keywords outside `script:` expand only `$VAR` / `${VAR}` (never `${VAR:0:7}`), so compute the value in an upstream job and pass it with a dotenv report; Jenkins Groovy `"…"` strings interpolate and `'…'` strings do not.
- **Release notes:** each channel writes its notes to a file in the job and hands that file to the provider release through the CLI's notes-file option, never an inline body. Variables must expand: build the file with an unquoted heredoc (`<< EOF`) or `printf`; a quoted heredoc (`<< 'EOF'`) is only for text that must stay literal. Contents: a title with the project name and version, the Downloads list (the five APK names from PART 4, each with a one-line description, the universal APK marked recommended), a pointer to `sha256.txt` / `sha512.txt`, then the changelog section. A guard step fails the job with `::error::` when the GENERATED part of the notes (everything above the changelog section, checked before the section is appended) still contains `${`, `{{` or a spec placeholder such as `{project_name}`, or when a listed APK is not among the staged assets, so an unexpanded variable can never reach a published release. The changelog section is copied verbatim and is exempt from the guard, because it is the project's own literal text (an entry may quote `${VAR}` or `{{ }}`). The section is capped at 100000 characters (a provider rejects a release body over 125000, such as GitHub): a longer section is cut after the last whole entry that fits and ends with a link line to `CHANGELOG.md` at the tag; the cap is one step of the shared notes script, the same in every provider's workflow.
- **Fork PRs:** they receive no secrets and no publish permissions; PR runs never need the keystore. The keystore hard-fail applies to the three release channels only.
- **Pull requests and merges:** a pull request (from a fork or a bot branch, the only kind there is) runs `ci.yml` and `security.yml` only — it never publishes a release. Merging into `main` is a push to `main`, which triggers `ci.yml`, `security.yml` and `devel.yml` (the rolling `devel` release); a beta and a stable release are each a tag push, never a merge. A PR and its target branch have different refs, so their concurrency groups never cancel each other.
- **Weekly security run:** `security.yml` also runs on a weekly cron (`0 6 * * 1`); the scheduled secret scan covers the full history (`verified` results only) and DependencyCheck (when `NVD_API_KEY` is set) re-checks the pinned dependencies against current advisories.
- **Structure validation** (in `ci.yml`): the required root files exist (`README.md`, `CHANGELOG.md`, `AI.md`, `IDEA.md`, `LICENSE.md`), no keystore or environment file is committed (`*.jks`, `*.keystore`, `.env` and `.env.*`; `.env.example` is allowed, as a file of placeholder values only), and `applicationId` in `app/build.gradle` equals IDEA.md `app_id`.
- **Workflow policy** (in `security.yml`): fails when any `uses:` line in `.github/`, `.gitea/` or `.forgejo/` is not pinned to a 40-character commit SHA.
- **Release pre-flight:** the devel job owns its rolling tag. `devel.yml` deletes the `devel` release and tag and recreates them at the current commit, as its final step and only after the build and asset staging succeeded, so a failed or cancelled run never removes the previous devel release; `beta.yml` never creates a tag: the `-beta` tag that triggered it exists already and is never deleted, recreated or moved, so it fails with an `::error::` message when it is not triggered by a tag ref or the tag is not `YYYYMMDDHHMMSS-beta` or `MAJOR.MINOR.PATCH-beta` (optional leading `v` or `V` on the SemVer form). The devel and beta jobs check out with `fetch-depth: 0`, and `contents: write` covers the devel tag push and the release upload. `release.yml` fails with an `::error::` message when it is not triggered by a tag ref, the tag contains whitespace or control characters, or the tag is not `MAJOR.MINOR.PATCH` with an optional leading `v` or `V` (a `-beta` tag is never released by it). Every validation failure uses `::error::` with a message that says what failed and what to do next.

## Post-Push CI Verification

`act --list -W {file}` and a local `make check`-equivalent pass only prove the workflow's syntax/job graph is valid and the code works in the local environment — they are not the real CI build. Every push to `main` triggers a real CI run on the provider's infrastructure with real secrets, real matrix jobs, and the selected project toolchain image (the maintained `casjaysdev/android:latest` image by default); any of those can fail even when every local check passed. Treating "local checks passed" as equivalent to "the build is green" is itself a bug.

After every push, check the triggered run's status:
- **GitHub**: `gh run list --branch {branch} --commit {sha} --limit 1` then `gh run watch {run-id} --interval 60 --exit-status` (or one `gh run view {run-id} --json status,conclusion`)
- **GitLab**: `curl -qsSf -H "PRIVATE-TOKEN: $GITLAB_TOKEN" ".../repository/commits/{sha}/statuses"`
- **Gitea / Forgejo**: `curl -qsSf -H "Authorization: token $TOKEN" ".../commits/{sha}/status"`
- **Jenkins**: read the job's `lastBuild/api/json` for `result` (no faster than every 60 seconds)

Build failed → this is a bug, not a note for later; diagnose the root cause and fix it with a follow-up commit — never leave the default branch red. Build pending/running → the task is not done yet; wait as "Waiting for CI" below says (never a tight polling loop). No CI config in the project → this step is a no-op.

**Waiting for CI (rate-limit safe).** A run takes minutes to tens of minutes, and every status call counts against the provider's API limit (GitHub allows 5,000 authenticated requests an hour, and `gh run watch` polls every 3 seconds by default), so the wait is ONE bounded wait, never a loop of status calls:
- **Find the run once:** `gh run list --branch {branch} --commit {sha} --limit 1`; the run normally appears within seconds, so retry that lookup at most 3 times, 15 seconds apart, and then stop and report "no run was triggered".
- **Then one long wait, in the background:** `gh run watch {run-id} --interval 60 --exit-status` started as a tracked background task whose exit wakes the work (its exit code is the result), or, with no `gh`, one `curl` status call every 60 seconds or slower. Never `gh run view` or `curl` in a loop shorter than 60 seconds, never several waits for one push, and never a wait for a run that cannot exist (a `[skip ci]` commit, a documentation-only push, a project with no CI config).
- **Budget:** at most about 30 status calls for one run. If the run is still going after the budget, report it as running with its URL and stop; do not keep polling.
- **Rate limit hit:** a `403` or `429` (or `gh api rate_limit` showing `remaining` near 0) ends the wait immediately: report the reset time and do not retry before it. Several repositories pushed in one task are checked one after another, once each, and only the latest push of a repository is checked.
- **Result:** one final `gh run view {run-id} --json status,conclusion,url` after the watch returns (or the last status call); a failure is then diagnosed from that run's failed-job log, fetched once.

---

# PART 13: RELEASE, SIGNING & F-DROID

## Store targets

Driven by `store_targets:` in IDEA.md. **Default: `fdroid, provider-releases`** — Play is opt-in.

- **provider-releases (always):** APK splits (PART 4 naming; the version lives in the tag, the release and `version.txt`, never in the file name) + checksums attached to a GitHub/GitLab/Gitea/Forgejo release, provider detected from `git remote get-url origin`.
- **fdroid (default):** F-Droid section below.
- **play (opt-in only):** adds `bundleRelease` AAB to `release.yml`, requires meeting Play's current target-SDK policy, and a data-safety form kept accurate in the repo (`metadata/play/`); Play inclusion never justifies adding Play Services to the app (PART 0).

## Release channels — one canonical flow

Every channel runs the same skeleton — only the context differs (trigger, tag, version identity, build variant, prerelease flag):

build (`VERSION` per the channel rule and `BUILD_EPOCH` captured once, both passed to Gradle as environment variables) → stage APK splits (PART 4 naming) + `mapping.txt` → `version.txt` (version, commit id, build epoch) → source archive (`git archive` → `{project_name}-source.tar.gz`) → SBOM (CycloneDX Gradle plugin → `{project_name}-sbom.cdx.json`) → aggregate `sha256.txt` + `sha512.txt` over every other staged asset, computed LAST from the same pre-captured asset list; neither manifest includes itself or the other manifest — never per-artifact `.sha256` sidecars → provenance attestation of every asset (GitHub only) → publish provider release.

| Channel | Workflow | Trigger | Tag | Version identity | Variant | Prerelease |
|---|---|---|---|---|---|---|
| stable | `release.yml` | tag push | `vX.Y.Z`, `VX.Y.Z` or `X.Y.Z` | tag without the `v` or `V` | `release` | no |
| beta | `beta.yml` | push of a `-beta` tag | `YYYYMMDDHHMMSS-beta`, or `MAJOR.MINOR.PATCH-beta` with an optional leading `v` or `V` (pushed by the maintainer) | the tag without a leading `v` or `V` | `release` | yes |
| devel | `devel.yml` | daily schedule + push to main | rolling `devel` — release and tag deleted + recreated on every run | short commit id | `devel` | yes |

- Release names: stable and beta the tag as pushed (`v1.2.3`, `1.2.3`, `20251205143022-beta`, `0.0.9-beta`), devel `Devel Build {commit id}`; beta and devel are marked prerelease, stable is marked latest. Only one devel release exists at any time.
- **No docker-image publishing in any channel** — this is an Android app; there is no runtime image to release. Builds execute inside the selected project toolchain image (PART 4): that is the toolchain, not a release artifact.
- The `devel` variant (PART 4) enables devel/debug features and the Debug Log; Logger sanitation (PART 6) applies in every variant.
- Asset names are identical across channels — channel identity lives in the tag, the release object, and `version.txt`, never in mutated filenames.

## Versioning

- Version identity uses the same rule as the go and rust templates: CI release = the stable tag without a leading `v` or `V` (`vX.Y.Z`, `VX.Y.Z` and `X.Y.Z` all give `X.Y.Z`; a tag ending in `-beta` is never a release); beta = the pushed `-beta` tag without a leading `v` or `V` (`YYYYMMDDHHMMSS-beta` or `MAJOR.MINOR.PATCH-beta`; CI never computes a stamp); devel = the short commit id; local Makefile builds = `VERSION` env (user override, AI never sets it) > non-empty `release.txt` > devel rule (short commit id; outside git the UTC build time `%Y%m%d%H%M`). CI never reads `release.txt` and never takes the version from the Makefile: it computes `VERSION` by this rule and passes it to Gradle.
- `release.txt` is optional and read only by the Makefile for local builds (`make build`, `make release`, the local `version.txt`); empty or missing means the devel rule.
- `versionName` is that `VERSION` in every channel and flavor, exposed as `BuildConfig.VERSION_NAME`; Gradle reads the `VERSION` environment variable (falling back to `devel` for IDE builds) and it is never hand-edited in `app/build.gradle`.
- `versionCode` is `BUILD_EPOCH / 60` (integer minutes since the Unix epoch) in every channel and flavor — never hand-maintained, so IDEA.md carries no version-code scheme. Stable tags are semver `X.Y.Z` with an optional leading `v` or `V`.
- `versionCode` is never 0: Android requires a positive integer. When `BUILD_EPOCH` is unset, empty, non-numeric or not positive (a plain IDE or `./gradlew` run outside the Makefile), Gradle falls back to the current time, and the result is floored at 1. The `fdroidRelease` flavor has no fallback and fails the build when `BUILD_EPOCH` is missing, because a fallback would make it non-reproducible.

```groovy
// versionName and versionCode come from the build environment (PART 13 → Versioning); never hand-edited.
def epochEnv = System.getenv('BUILD_EPOCH')
def buildEpoch = (epochEnv != null && epochEnv.isLong() && epochEnv.toLong() > 0L) ? epochEnv.toLong() : (System.currentTimeMillis() / 1000L).toLong()
def buildVersion = System.getenv('VERSION') ?: 'devel'
// the fdroidRelease flavor has no fallback: a missing BUILD_EPOCH fails the build
if (gradle.startParameter.taskNames.any { it.toLowerCase().contains('fdroid') } && !(epochEnv != null && epochEnv.isLong() && epochEnv.toLong() > 0L)) {
    throw new GradleException('BUILD_EPOCH is required for the fdroidRelease flavor')
}

android {
    defaultConfig {
        versionName buildVersion
        versionCode Math.max(1, buildEpoch.intdiv(60L).intValue())
        buildConfigField "String", "VERSION_NAME", "\"${buildVersion}\""
        buildConfigField "long", "BUILD_EPOCH", "${buildEpoch}L"
    }
}
```
- **Short commit id** (devel channel's version identity, `version.txt`): `git rev-parse --short=7 HEAD` — pin the explicit 7-char length; git's unpinned `--short HEAD` auto-abbreviates and grows past 7 chars as the repo's commit count increases, producing inconsistent-length ids across builds.
- **`BUILD_EPOCH` is embedded in every build, local and CI** — captured once per build (`date -u +%s`) and exposed as a `BuildConfig` field and the source of `versionCode`; the `fdroidRelease` flavor pins it to the tag commit's epoch (`git log -1 --format=%ct`) to stay reproducible.
- Release notes generated from `CHANGELOG.md [Unreleased]`, which moves to a versioned section at tag time.

### APK updates

Users update by installing a newer APK over the installed one (sideload, an APK-tracking updater, `adb install -r`), across channels. Android accepts that only when all of these hold:

- Same `applicationId` and same signing key in every channel (see Signing); a different key forces an uninstall and loses all app data. F-Droid signs with its own key, so a provider-release APK and an F-Droid APK never update each other.
- `versionCode` never decreases between installs. An equal `versionCode` installs as an in-place update; a lower one is rejected as a downgrade and needs an uninstall.
- `versionCode` is `BUILD_EPOCH / 60`, so every later build is newer than every earlier one, across all channels: devel to devel, devel to beta, and a stable release to any later beta or devel build update in place. Only the reverse crosses a downgrade: going from a devel or beta build to a stable release that was built earlier needs an uninstall, so tell the user to export a backup (PART 10) first.
- `versionName` is the channel `VERSION` (commit id, `YYYYMMDDHHMMSS-beta`, `X.Y.Z-beta` or `X.Y.Z`), so the installer and the user see exactly which build is installed. A new devel build is also recognised by the release name `Devel Build {commit id}`, `version.txt` and the asset checksums.
- The rolling `devel` release is deleted and recreated on every run, so asset names and the release's download URLs stay identical across channels and runs; never rename assets, the release or the tag per run, or updaters pointed at them stop finding new builds.
- The `fdroidRelease` flavor pins `BUILD_EPOCH` to the tag commit's epoch, so its `versionCode` is reproducible: the F-Droid `Builds:` entry for a tag uses `git log -1 --format=%ct {tag}` divided by 60 (integer division), and `versionName` is the tag without `v`.

## Signing

- Debug/dev: locally generated, gitignored, never-committed dev keystore (documented dev-only, PART 3).
- Release: CI-injected keystore (`KEYSTORE_BASE64` + passwords as secrets). The production keystore file never exists in the repo or on dev machines.
- Losing the production keystore is unrecoverable for updates — IDEA.md records where it is escrowed.

### `KEYSTORE_PASSWORD` / `KEY_PASSWORD` resolution

Always use the CI secret / env var — never a hardcoded fallback, and never an ephemeral/generated fallback. This applies uniformly to **all three channels** (`devel.yml`, `beta.yml`, `release.yml`): every channel is a release, every APK it produces must chain to the one escrowed production key, so every channel hard-fails the same way when the secrets aren't configured.

| Context | Value |
|---|---|
| Local (dev keystore) | `password` — set as a `Makefile` `?=` default (`KEYSTORE_PASSWORD ?= password`, `KEY_PASSWORD ?= password`, both `export`ed), never overridden by CI since `?=` skips already-exported vars; fixed because `keystore.jks` is a throwaway dev artifact regenerated by `scripts/generate-keystore.sh` |
| CI/CD, all channels (`devel.yml`, `beta.yml`, `release.yml`) | `secrets.KEYSTORE_BASE64` and `secrets.KEYSTORE_PASSWORD` are **required** — the step hard-fails (`exit 78`, invalid configuration) with an actionable `::error::` message naming the exact missing secret and where to set it (repo Settings > Secrets and Variables > Actions) if either is absent. `secrets.KEY_PASSWORD` is optional and falls back to `KEYSTORE_PASSWORD` itself (`${KEY_PW:-$KEYSTORE_PW}`) — never a hardcoded literal — matching how the project's release keystore was generated (key shares the store password when no separate key password was set) |

No channel — including `devel.yml` on a fork or before secrets are provisioned — ever falls back to a generated/ephemeral keystore. A fallback build would be update-compatible with nothing and silently misleading; failing loudly with setup instructions is preferred over shipping a broken artifact.

Sample resolution step (applies identically to all three workflows):

```yaml
- name: Decode and setup keystore
  env:
    KEYSTORE_B64: ${{ secrets.KEYSTORE_BASE64 }}
    KEYSTORE_PW: ${{ secrets.KEYSTORE_PASSWORD }}
    KEY_PW: ${{ secrets.KEY_PASSWORD }}
  run: |
    # Read secrets from the environment, never via GitHub expression
    # interpolation inside the script body — interpolation splices the
    # value into the generated shell text, where a newline or quote in
    # the secret becomes executable script.
    if [ -z "$KEYSTORE_B64" ]; then
      echo "::error::KEYSTORE_BASE64 secret is not set. Add it under repo Settings > Secrets and Variables > Actions." >&2
      exit 78
    fi
    if [ -z "$KEYSTORE_PW" ]; then
      echo "::error::KEYSTORE_BASE64 is set but KEYSTORE_PASSWORD is missing. Add it under repo Settings > Secrets and Variables > Actions." >&2
      exit 78
    fi
    printf '%s' "$KEYSTORE_B64" | base64 -d > keystore.jks
    {
      echo "KEYSTORE_PASSWORD=${KEYSTORE_PW}"
      echo "KEY_PASSWORD=${KEY_PW:-$KEYSTORE_PW}"
    } >> "$GITHUB_ENV"
    echo "Keystore decoded and ready"
```

`$GITHUB_ENV` is used on GitHub, Gitea and Forgejo alike (Forgejo sets no `GITEA_ENV`); GitLab and Jenkins export the two variables in the job script instead. The hard-fail checks are identical on every provider.

Never commit a fixed fallback password (the `Makefile`'s dev-keystore default excepted, since that keystore is itself a throwaway, gitignored, never-committed dev artifact regenerated on demand).

## R8 / ProGuard

- Release builds: minify + shrinkResources ON; keep rules per reflective dependency (Room, serialization, crypto providers) in `proguard-rules.pro`, each rule commented with why.
- `mapping.txt` uploaded as a release asset for crash de-obfuscation.

## Play Protect & sideload warnings

Sideloaded provider-release APKs can trigger a Play Protect "unsafe app blocked / app not verified" warning even when the app is completely clean: the heuristic flags R8-obfuscated APKs signed by a certificate Google has never seen with a low install base. This is inherent to sideloading a new app, not a defect to fix in code.

- The remedy is certificate-identity consistency + time: sign every release with the same escrowed production keystore forever; the warning fades as the certificate accrues installs.
- **Never disable R8/minification to appease the heuristic** — that trades a cosmetic warning for a real regression; the R8 rules above stay mandatory.
- `mapping.txt` stays a release asset so obfuscated crash reports remain diagnosable.
- F-Droid installs don't hit this path — F-Droid signs with its own key and users install through the F-Droid client.

## F-Droid (default target; skip only if removed from `store_targets`)

- Dedicated `fdroidRelease` flavor: reproducible — deterministic R8 (`proguard-fdroid.pro` exports seeds/usage/mapping), no proprietary deps, no network at build time beyond declared Gradle deps.
- `metadata/{app_id}.yml`: categories, license, source/issue/changelog URLs, `Builds:` entry per released tag.
- CI builds the flavor as a smoke test only — F-Droid signs and publishes its own APKs; never upload self-built fdroid APKs.

## In-app changelog

If the app shows a "What's New" screen, its asset (`app/src/main/assets/whats_new.md`) is updated in the same commit as the user-visible change, alongside `CHANGELOG.md` (PART 1 changelog gate).

---

# PART 14: IDEA.md REFERENCE

`IDEA.md` holds everything project-specific this specification deliberately leaves open:

```markdown
## Project description
{Brief description of what the app does, its primary users, and what problem it
solves. Free-form prose, 1–3 paragraphs.}

## Project variables
project_name: ...
project_org: ...
# STABLE — set at first-time setup; change only on an explicit rename or fork reset
internal_name: ...
# STABLE — set at first-time setup; change only on an explicit rename or fork reset
internal_org: ...
# FROZEN across renames — from the shipped applicationId if the app already exists; reset on a fork
app_id: ...
# Default 24, or the shipped value for an existing app
min_sdk: 24
license: MIT
# compose (new apps) or views (existing apps)
ui_toolkit: compose
# manual (default), koin, or hilt (declared need only)
di: manual
# play is opt-in
store_targets: fdroid, provider-releases
# add wear/tv/auto/widget as needed
form_factors: phone

### Applicability
database: yes|no
network: yes|no
notifications: yes|no
background_work: yes|no
backup_sync: yes|no
media: yes|no
dynamic_color: yes|no

### Toolchain
# Only if overriding casjaysdev/android:latest — document why
build_image: casjaysdev/android:latest
kotlin: ...
agp: ...
gradle: ...
compile_sdk: ...
target_sdk: ...

## Business logic

### Features
# App domain: feature list, package map additions, canonical user flows,
# permission justifications (PART 2), sync coverage matrix (if PART 10 applies),
# notification channel table + FG service type justifications (PART 8),
# HTTP client choice (PART 9), theme list, supported locales

### UI components
# Components beyond Material 3 (name, composable or view, variants, states) and the screen kind of each screen (PART 7);
# "No project-defined components." when there are none

### Preferences
# One row per preference key: key, type, default, description (PART 5); the wrapper test asserts the defaults

### Release
# Keystore escrow location (never the keystore itself), release cadence,
# crash-reporting endpoint if the ACRA-style opt-in is used (PART 2)
```

**Bootstrap order for a new app:** IDEA.md variables → PART 3 skeleton → PART 4 toolchain + `make check` green in Docker → PART 12 security workflows → first feature → `ci.yml` and the channel workflows last.
