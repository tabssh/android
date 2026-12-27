# TabSSH Scripts Directory

Essential scripts for building, testing, and releasing TabSSH Android.

## 📋 Quick Reference

### Before Every Commit
```bash
./scripts/pre-commit-check.sh
```
**Always run this before committing!** Catches compilation errors and build failures.

### Build & Install
```bash
# Full clean and rebuild
./scripts/clean-build.sh

# Install to connected device
./scripts/install-to-device.sh
```

### Development
```bash
# Quick error count (use `make check`)
make check

# Enter Docker dev shell
./scripts/dev-shell.sh
```

### Release Management
```bash
# Prepare F-Droid submission
./scripts/prepare-fdroid-submission.sh

# Send release notifications
./scripts/notify-release.sh v1.0.0
```

---

## 📖 Detailed Documentation

### pre-commit-check.sh
**Purpose:** Comprehensive pre-commit validation  
**Run Time:** ~6-8 minutes  
**When to use:** Before every `git commit`

Performs 3 checks:
1. ✅ Compilation errors (must be 0)
2. ✅ Debug build (must succeed)
3. ✅ APK generation (must create 5 APKs)

**Exit codes:**
- `0` - All checks passed, safe to commit
- `1` - Checks failed, DO NOT commit

**Example:**
```bash
./scripts/pre-commit-check.sh
# If passed:
git add -A
git commit -m "Your message"
git push origin main
```

---

### fetch-robolectric-jars.sh

Restores the offline Android jars the JVM tests run on, into
`$PROJECT_TMP_DIR/android/robolectric-cache`. `make check` runs it first
(`make fetch-robolectric` on its own). Jars already present with the right
checksum are kept.

### Generated app inputs

`make build` stages Mosh, Tor and SPICE native libraries under
`$PROJECT_TMP_DIR/android/build/generated/nativeLibs/<abi>/` and Nerd Font
assets under `$PROJECT_TMP_DIR/android/build/generated/assets/fonts/`.
Gradle packages these generated source directories into the APK. They stay
outside the checkout and `make clean` removes them with the other Android
build outputs. The fetch scripts skip complete existing sets; pass `--force`
to refresh a set.

The dependency cross-compile scripts in `deps/prereqs/{mosh,tor,spice}/`
require `OUT_DIR` and write each ABI result under `$OUT_DIR/<abi>/`. CI mounts
that output from the project temp tree, while keeping dependency sources
read-only.

### gradle-bootstrap.sh

`gradle-bootstrap.sh [build-cache-cap-mb]` checks that
`GRADLE_USER_HOME` is `$PROJECT_TMP_DIR/android/gradle`, creates the project
build directories, seeds the toolchain image's wrapper distribution when
needed, and applies the configured build-cache size cap. It runs inside the
Android toolchain container before Gradle.

### Release changelog helpers

`append-release-changelog.sh NOTES_FILE SECTION VERSION TAG CHANGELOG_URL`
appends the selected changelog section to a generated release-notes file. A
section over 100000 characters is trimmed at a whole-entry boundary and ends
with a link to the tag's full changelog. Set `CHANGELOG_FILE` to select a
different changelog path; otherwise it reads `CHANGELOG.md`.

`test-release-notes.sh` exercises the whole-entry boundary, size cap, and
tag-specific link. CI runs it from the project checkout; its temporary data
is created and removed under `$PROJECT_TMP_DIR/runs/`.

### clean-build.sh
**Purpose:** Full clean and rebuild from scratch  
**Run Time:** ~10-12 minutes  
**When to use:** 
- Build acting strange
- After major changes
- Before important releases

Removes all build artifacts and Gradle cache, then runs fresh build.

---

### install-to-device.sh
**Purpose:** Install TabSSH APK to connected Android device via ADB  
**Run Time:** ~10-30 seconds  
**When to use:** Testing on real device

**Auto-detects APKs in this order:**
1. Specified path: `./scripts/install-to-device.sh /path/to/apk`
2. `binaries/tabssh-android-universal.apk` (debug build)
3. `app/build/outputs/apk/debug/tabssh-android-universal.apk`
4. `releases/tabssh-android-universal.apk` (release build)
5. Legacy fallbacks for partially-rebuilt trees: `binaries/tabssh-universal.apk` and `app-universal-debug.apk`

**Prerequisites:**
- ADB installed (Android SDK Platform Tools)
- Device connected via USB
- USB debugging enabled
- Device authorized

**Example:**
```bash
# Install debug build
make build
./scripts/install-to-device.sh

# Install release build
make release
./scripts/install-to-device.sh releases/tabssh-android-universal.apk

# View logs after install
make logs
```

---

### trim-build.sh
**Purpose:** Empty the build outputs and Gradle build cache once together they reach the size cap; the `Makefile` runs it inside the container before Gradle.

### dev-shell.sh
**Purpose:** Enter TabSSH Android development container shell
**Run Time:** ~5 seconds
**When to use:**
- Manual Gradle commands
- Debugging build issues
- Exploring build environment

**Example:**
```bash
./scripts/dev-shell.sh
# Now in container:
./gradlew tasks
./gradlew assembleDebug
exit
```

For a fast error-count check use `make check` instead — it runs the
same `compileDebugKotlin` invocation under the same Docker image.

---

### prepare-fdroid-submission.sh
**Purpose:** Generate F-Droid submission package  
**Run Time:** ~5 seconds  
**When to use:** Preparing F-Droid app submission

Creates `fdroid-submission/` directory with:
- `RFP_SUBMISSION.md` - Request for Packaging text
- `COMPLIANCE_CHECKLIST.md` - F-Droid compliance verification
- Metadata files for F-Droid

**Example:**
```bash
./scripts/prepare-fdroid-submission.sh
# Upload fdroid-submission/ contents to:
# https://gitlab.com/fdroid/rfp/-/issues/new
```

---

### notify-release.sh
**Purpose:** Send release notifications to community channels  
**Run Time:** ~10 seconds  
**When to use:** After publishing new release

Sends notifications to:
- Matrix (if `MATRIX_TOKEN` set)
- Mastodon (if `MASTODON_TOKEN` set)
- Discord (if `DISCORD_WEBHOOK` set)
- Generates `release-message.txt` for manual posting

**Example:**
```bash
# After `make release`:
export MATRIX_TOKEN="your_token"
export MASTODON_TOKEN="your_token"
./scripts/notify-release.sh v1.0.0
```

---

## 🔧 Integration with Makefile

These scripts integrate with Makefile commands:

| Makefile Command | Script(s) Used |
|------------------|----------------|
| `make build` | Uses `build.sh` (root) with Docker |
| `make release` | Uses `build.sh` + GitHub CLI |
| `make clean` | Direct Gradle/filesystem commands |
| `make install` | Installs through ADB in the Android toolchain container |
| `make logs` | Reads logcat through ADB in the Android toolchain container |

**Pre-commit workflow:**
```bash
# 1. Make changes
vim app/src/main/java/...

# 2. Test locally
./scripts/pre-commit-check.sh

# 3. If passed, commit
git add -A
git commit -m "Fix: description"
git push origin main
```

---

## 🚫 Removed Scripts

The following outdated scripts were removed (as of 2026-02-10):

### Removed: fix/ directory (10 scripts)
- All error-fixing scripts removed (errors already fixed)
- Legacy scripts from initial development phase
- No longer needed with 0 compilation errors

### Removed: Outdated check scripts
- `check/docker-check-errors.sh` - Replaced by `pre-commit-check.sh`
- `check/get-errors.sh` - Legacy error extraction
- `check/get-unique-errors.sh` - Legacy error extraction

### Removed: Outdated build scripts
- `build-and-validate.sh` - Replaced by `pre-commit-check.sh`
- `comprehensive-validation.sh` - Incomplete/outdated
- `validate-implementation.sh` - Incomplete/outdated

**If you need these scripts, check git history:**
```bash
git log --all --full-history -- scripts/fix/
git checkout <commit> -- scripts/fix/script-name.sh
```

---

## 📊 Script Maintenance

### Adding New Scripts

1. Create script in appropriate directory:
   - `scripts/` - Main scripts (build, release, dev tooling, test sshd, etc.)
   - `tests/` - Reserve for actual test code (instrumented / JUnit / integration). Don't put build helpers here.
   - `docker/` - Dockerfiles + compose files only.
   - `deps/` - Test fixtures that ship as containers (e.g. `deps/tests/sshd/`) live here.

2. Make executable:
   ```bash
   chmod +x scripts/your-script.sh
   ```

3. Add documentation to this README

4. Test before committing:
   ```bash
   ./scripts/your-script.sh
   ./scripts/pre-commit-check.sh
   ```

### Script Standards

All scripts should:
- ✅ Use `#!/bin/bash` shebang
- ✅ Include descriptive header comment
- ✅ Use `set -e` for error handling
- ✅ Provide colored output (GREEN, RED, YELLOW, BLUE)
- ✅ Include usage examples in comments
- ✅ Exit with proper exit codes (0=success, 1=failure)
- ✅ Be idempotent (safe to run multiple times)

---

## 🆘 Troubleshooting

### "Docker not found"
```bash
# Install Docker:
# - Ubuntu: sudo apt install docker.io
# - macOS: brew install docker
# - Arch: sudo pacman -S docker
```

### "Docker image not found"
```bash
make dev  # Builds tabssh-android image
```

### "ADB not found"
```bash
# Install Android SDK Platform Tools
# Ubuntu: sudo apt install android-tools-adb
# macOS: brew install android-platform-tools
# Manual: https://developer.android.com/tools/releases/platform-tools
```

### "No devices connected"
```bash
# Enable USB debugging:
# 1. Settings → About phone → Tap "Build number" 7 times
# 2. Settings → Developer options → USB debugging ON
# 3. Connect device, authorize computer
# 4. Verify: adb devices
```

### Build fails with permission errors
```bash
# Fix Docker permissions (Linux):
sudo usermod -aG docker $USER
newgrp docker
```

---

## 📚 Related Documentation

- **Makefile** - Build automation (see `make help`)
- **AI.md** - Engineering specification (read-only)
- **SPEC.md** - Project-specific rule overrides of AI.md
- **IDEA.md** - Project plan: variables and business logic
- **README.md** - Project overview
- **.github/workflows/** - CI/CD workflows

---

**Last Updated:** 2026-02-10  
**TabSSH Version:** 1.0.0
