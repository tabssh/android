// Jenkins mirror of .github/workflows/{ci,security,beta,release,devel}.yml
// (AI.md PART 12). Same gates, Declarative Pipeline syntax: Build/Test run
// in parallel with Security; the release-channel stages (Devel/Beta/
// Release) run the canonical skeleton (AI.md PART 13) when their trigger
// condition matches. All stages run in casjaysdev/android - digest-pinned,
// never :latest - no inline tool install. Markdown-only commits end their
// message with [skip ci] (SCM Skip plugin); Jenkins has no negated path filter.

// Shared shell fragments. Every sh step starts with prelude(): a bash shebang
// (Jenkins honors it instead of the default sh -xe), pipefail, and the bounded
// Gradle retry function gw.
def prelude() {
    return '''#!/bin/bash
set -eo pipefail
REMOTE_URL="${GIT_URL:-$(git config --get remote.origin.url)}"
case "$REMOTE_URL" in
  *://*) REMOTE_PATH="${REMOTE_URL#*://}"; REMOTE_PATH="${REMOTE_PATH#*/}" ;;
  *@*:* ) REMOTE_PATH="${REMOTE_URL#*:}" ;;
  *) echo "ERROR: cannot derive PROJECT_ORG from GIT_URL/remote.origin.url" >&2; exit 78 ;;
esac
REMOTE_PATH="${REMOTE_PATH%.git}"
PROJECT_ORG="${REMOTE_PATH%%/*}"
PROJECT_RUN_SUFFIX="$(printf '%s' "${BUILD_TAG:-${BUILD_NUMBER:-local}}" | tr -c 'A-Za-z0-9._-' '-')"
eval "$(bash scripts/resolve-project-temp.sh "$PROJECT_ORG" "$PROJECT_RUN_SUFFIX")"
trap 'bash scripts/cleanup-project-temp-run.sh "$PROJECT_TMP_DIR" "$RUN_DIR"' EXIT
bash scripts/gradle-bootstrap.sh
# Bounded retry (3 attempts) of a Gradle invocation, for transient plugin and
# dependency resolution failures only; any other failure fails on the first attempt.
gw() {
  local attempt rc log
  : "${RUN_DIR:?RUN_DIR must be resolved before Gradle}"
  log="$(mktemp "$RUN_DIR/gradle-retry.XXXXXX")"
  for attempt in 1 2 3; do
    bash scripts/gradle-bootstrap.sh || { rc=$?; rm -f -- "$log"; return "$rc"; }
    { ./gradlew --project-cache-dir "$PROJECT_TMP_DIR/android/project-cache" --no-problems-report "$@" 2>&1 | tee "$log"; rc=${PIPESTATUS[0]}; } || true
    if [ "$rc" -eq 0 ]; then
      rm -f "$log"
      return 0
    fi
    if [ "$attempt" -lt 3 ] && grep -qE "Plugin [[]id: .*was not found|Could not resolve|Could not GET|Could not HEAD|Read timed out|Connection (reset|refused)|Unable to tunnel|Received status code 5" "$log"; then
      echo "WARNING: Gradle attempt $attempt failed on a transient resolution error; retrying in 20s" >&2
      sleep 20
      continue
    fi
    rm -f "$log"
    return "$rc"
  done
}
'''
}

def projectTempDockerArgs() {
    if (!env.HOME) {
        error('Jenkins agent HOME is required to mount the persistent project temp directory')
    }
    return "-u 0:0 -v '${env.HOME}/.local/tmp:/jenkins-project-temp' -e TMPDIR=/jenkins-project-temp"
}

def keystoreShell() {
    return '''if [ -z "${KEYSTORE_BASE64:-}" ]; then
  echo "ERROR: KEYSTORE_BASE64 credential is not set. Add it under Manage Jenkins > Credentials." >&2
  exit 78
fi
if [ -z "${KEYSTORE_PASSWORD:-}" ]; then
  echo "ERROR: KEYSTORE_BASE64 is set but KEYSTORE_PASSWORD is missing. Add it under Manage Jenkins > Credentials." >&2
  exit 78
fi
umask 077
export KEYSTORE_PATH="$RUN_DIR/keystore.jks"
printf '%s' "$KEYSTORE_BASE64" | base64 -d > "$KEYSTORE_PATH"
'''
}

def nativeShell() {
    return '''SLUG="$(git config --get remote.origin.url | sed -E 's#(\\.git)?$##; s#^.*[:/]([^/]+/[^/]+)$#\\1#')"
chmod +x scripts/fetch-mosh-binaries.sh scripts/fetch-spice-libs.sh scripts/fetch-tor-binaries.sh scripts/fetch-fonts.sh
TABSSH_REPO="$SLUG" scripts/fetch-mosh-binaries.sh
TABSSH_REPO="$SLUG" scripts/fetch-spice-libs.sh
TABSSH_REPO="$SLUG" scripts/fetch-tor-binaries.sh
scripts/fetch-fonts.sh
NATIVE_LIB_DIR="${PROJECT_TMP_DIR}/android/build/generated/nativeLibs"
FONT_DIR="${PROJECT_TMP_DIR}/android/build/generated/assets/fonts"
for abi in arm64-v8a armeabi-v7a x86_64 x86; do
  for lib in libmosh-client.so libtabssh_native.so libtor.so; do
    if [ ! -f "$NATIVE_LIB_DIR/$abi/$lib" ]; then
      echo "ERROR: $lib missing for $abi - every published build must bundle mosh, SPICE and Tor for all ABIs" >&2
      exit 1
    fi
  done
done
FONTS=$(find "$FONT_DIR" -maxdepth 1 -type f -name '*.ttf' | wc -l)
if [ "$FONTS" -lt 9 ]; then
  echo "ERROR: Only $FONTS of 9 bundled Nerd Fonts present in the generated asset directory" >&2
  exit 1
fi
'''
}

def stageShell(String flavor) {
    return '''mkdir -p "$RELEASE_DIR"
cp "${PROJECT_TMP_DIR}/android/build/app/outputs/apk/@FLAVOR@/"*-android-*.apk "$RELEASE_DIR/"
PROJECT_NAME="$(basename "$(ls "$RELEASE_DIR"/*-android-universal.apk | head -1)" -android-universal.apk)"
cp "${PROJECT_TMP_DIR}/android/build/app/outputs/mapping/@FLAVOR@/mapping.txt" "$RELEASE_DIR/mapping.txt"
printf 'version: %s\ncommit: %s\nbuild_epoch: %s\n' "$VERSION" "$(git rev-parse HEAD)" "$BUILD_EPOCH" > "$RELEASE_DIR/version.txt"
git archive --format=tar.gz -o "$RELEASE_DIR/${PROJECT_NAME}-source.tar.gz" HEAD
SBOM=$(find "${PROJECT_TMP_DIR}/android/build/app" \( -name '*.json' -a -path '*cyclonedx*' \) -o -name 'bom.json' | head -1)
if [ -z "$SBOM" ]; then
  echo "ERROR: CycloneDX SBOM not found under $PROJECT_TMP_DIR/android/build/app" >&2
  exit 1
fi
cp "$SBOM" "$RELEASE_DIR/${PROJECT_NAME}-sbom.cdx.json"
cd "$RELEASE_DIR"
shopt -s nullglob
staged_assets=(*)
if [ "${#staged_assets[@]}" -eq 0 ]; then
  echo "ERROR: no staged release assets were found" >&2
  exit 1
fi
sha256sum -- "${staged_assets[@]}" > sha256.txt.tmp && mv sha256.txt.tmp sha256.txt
sha512sum -- "${staged_assets[@]}" > sha512.txt.tmp && mv sha512.txt.tmp sha512.txt
ls -lh
cd "$WORKSPACE"
'''.replace('@FLAVOR@', flavor)
}

def notesShell() {
    return '''{
  printf '# %s %s\n\n' "$PROJECT_NAME" "$NOTES_HEADING"
  if [ -n "${NOTES_INTRO:-}" ]; then
    printf '%s\n\n' "$NOTES_INTRO"
  fi
  printf '## Downloads\n\n'
  printf -- '- **%s-android-universal.apk** - Recommended (works on all devices)\n' "$PROJECT_NAME"
  printf -- '- **%s-android-arm64.apk** - Modern ARM 64-bit devices\n' "$PROJECT_NAME"
  printf -- '- **%s-android-arm.apk** - Older ARM 32-bit devices\n' "$PROJECT_NAME"
  printf -- '- **%s-android-amd64.apk** - x86_64 (emulators, Chromebooks)\n' "$PROJECT_NAME"
  printf -- '- **%s-android-x86.apk** - x86 32-bit (older emulators)\n\n' "$PROJECT_NAME"
  printf 'Checksums: see `sha256.txt` / `sha512.txt` release assets.\n\n'
} > "$NOTES_FILE"
if grep -nE '\\$\\{|\\{\\{|\\{(project_name|project_org|version)\\}' "$NOTES_FILE"; then
  echo "ERROR: release notes still contain an unexpanded variable or placeholder. Build them with printf so shell variables expand." >&2
  exit 1
fi
for apk in universal arm64 arm amd64 x86; do
  if [ ! -f "$RELEASE_DIR/${PROJECT_NAME}-android-${apk}.apk" ]; then
    echo "ERROR: release notes list ${PROJECT_NAME}-android-${apk}.apk but the APK is not staged under $RELEASE_DIR." >&2
    exit 1
  fi
done
TAG_FOR_LINK="${TAG_NAME:-devel}"
CHANGELOG_BASE="$(git config --get remote.origin.url | sed -E 's#\\.git$##; s#^git@([^:]+):#https://\\1/#')"
CHANGELOG_HOST="$(printf '%s' "$CHANGELOG_BASE" | sed -E 's#^[a-z+]+://([^@/]*@)?([^/:]+).*#\\2#')"
case "$CHANGELOG_HOST" in
  github.com) CHANGELOG_ROUTE=blob ;;
  *gitlab*) CHANGELOG_ROUTE=-/blob ;;
  *) CHANGELOG_ROUTE=src/tag ;;
esac
if [ -n "${CL_VERSION:-}" ]; then SECTION_MODE=stable; else SECTION_MODE=unreleased; fi
bash scripts/append-release-changelog.sh "$NOTES_FILE" "$SECTION_MODE" \
  "${CL_VERSION:-}" "$TAG_FOR_LINK" \
  "$CHANGELOG_BASE/$CHANGELOG_ROUTE/$TAG_FOR_LINK/CHANGELOG.md"
'''
}

def publishShell() {
    return '''RELEASE_SHA="$(git rev-parse HEAD)"
URL="$(git config --get remote.origin.url)"
HOST="$(printf '%s' "$URL" | sed -E 's#^[a-z+]+://([^@/]*@)?([^/:]+).*#\\2#; s#^[^@]+@([^:]+):.*#\\1#')"
case "$HOST" in
  github.com) RELEASE_PROVIDER=github ;;
  *gitlab*) RELEASE_PROVIDER=gitlab ;;
  *forgejo* | *codeberg*) RELEASE_PROVIDER=forgejo ;;
  *) RELEASE_PROVIDER=gitea ;;
esac
if [ "$RELEASE_PROVIDER" = github ]; then
  export GH_TOKEN="$RELEASE_TOKEN"
  rel_delete() { gh release delete "$REL_TAG" --repo "$SLUG" --yes --cleanup-tag || true; }
  rel_create() { gh release create "$REL_TAG" "$RELEASE_DIR"/* --repo "$SLUG" --title "$REL_TITLE" --notes-file "$NOTES_FILE" --target "$RELEASE_SHA" "$REL_FLAG"; }
else
  export PROVIDER="$RELEASE_PROVIDER" TOKEN="$RELEASE_TOKEN"
  if [ "$RELEASE_PROVIDER" = gitlab ]; then
    export API_URL="https://$HOST/api/v4" REPO="$(printf '%s' "$SLUG" | sed 's#/#%2F#g')" PACKAGE="$(basename "$SLUG")"
  else
    export API_URL="https://$HOST/api/v1" REPO="$SLUG"
  fi
  rel_delete() { bash scripts/provider-release.sh delete "$REL_TAG" || true; }
  rel_create() { bash scripts/provider-release.sh create "$REL_TAG" "$REL_TITLE" "$NOTES_FILE" "$REL_PRE" "$RELEASE_SHA" "$RELEASE_DIR"/*; }
fi
for attempt in 1 2 3; do
  if [ "$REL_REPLACE" = true ] || [ "$attempt" -gt 1 ]; then
    rel_delete
  fi
  if rel_create; then
    echo "Release $REL_TAG created on attempt $attempt"
    break
  fi
  if [ "$attempt" -eq 3 ]; then
    echo "ERROR: release creation failed after 3 attempts. Check the RELEASE_TOKEN credential and API access." >&2
    exit 1
  fi
  echo "Release attempt $attempt failed" >&2
  sleep 15
done
'''
}

def validateShell() {
    return '''for f in README.md CHANGELOG.md AI.md IDEA.md LICENSE.md; do
  if [ ! -f "$f" ]; then
    echo "ERROR: required root file $f is missing. Add it to the repository root." >&2
    exit 1
  fi
done
if git ls-files | grep -E '(\\.jks|\\.keystore)$|(^|/)\\.env' | grep -v -- '\\.env\\.example$' | grep -q .; then
  echo "ERROR: a keystore or .env file is tracked by git. Remove it from the index and add it to .gitignore." >&2
  exit 1
fi
APP_ID="$(sed -n 's/^app_id:[[:space:]]*//p' IDEA.md | head -1)"
GRADLE_ID="$(sed -n 's/^[[:space:]]*applicationId[[:space:]]*["'"'"']\\([^"'"'"']*\\)["'"'"'].*/\\1/p' app/build.gradle | head -1)"
if [ -z "$APP_ID" ] || [ "$APP_ID" != "$GRADLE_ID" ]; then
  echo "ERROR: applicationId '$GRADLE_ID' in app/build.gradle does not match app_id '$APP_ID' in IDEA.md. Fix whichever is wrong; a shipped applicationId never changes." >&2
  exit 1
fi
PKG_DIR="app/src/main/java/$(printf '%s' "$APP_ID" | tr . /)"
if [ -f "metadata/${APP_ID}.yml" ]; then
  if grep -q "Categories:" "metadata/${APP_ID}.yml" && \\
     grep -q "License: GPL-3.0-or-later" "metadata/${APP_ID}.yml" && \\
     grep -q "Summary:" "metadata/${APP_ID}.yml"; then
    echo "F-Droid metadata is valid"
  else
    echo "ERROR: F-Droid metadata metadata/${APP_ID}.yml is incomplete (needs Categories, License: GPL-3.0-or-later, Summary)." >&2
    exit 1
  fi
else
  echo "ERROR: F-Droid metadata metadata/${APP_ID}.yml is missing." >&2
  exit 1
fi
if grep -raE 'password.*=.*"[^"]{6,}"' app/src/main/java/ | grep -v "// " | grep -v "test-password" | grep -v "getString" | grep -v "optString" | grep -v "text.toString()" | grep -v "fun set.*Password" | grep -v "= setString" | grep -v '\\.summary = "' | grep -v 'Password set' | grep -v 'passwordIcon' | grep -v 'hasPassword' | grep -v '\\.hint = "' | grep -v "Logger.kt" | grep -v "Regex(" | grep -v "JsonObject\\|JsonArray\\|jsonObject\\|jsonArray\\|Map<String" | grep -v "encryptedLabel" | grep -v '\\.error = "' | grep -v '"xxxxx"' | grep -v '\\["password"\\]'; then
  echo "ERROR: hardcoded passwords found. Move them to the encrypted credential store." >&2
  exit 1
fi
MISSING_COUNT=0
for file in \\
  "${PKG_DIR}/TabSSHApplication.kt" \\
  "${PKG_DIR}/storage/database/TabSSHDatabase.kt" \\
  "${PKG_DIR}/ssh/connection/SSHSessionManager.kt" \\
  "${PKG_DIR}/terminal/emulator/TerminalEmulator.kt" \\
  "${PKG_DIR}/ui/tabs/TabManager.kt" \\
  "${PKG_DIR}/crypto/storage/SecurePasswordManager.kt" \\
  "${PKG_DIR}/themes/definitions/ThemeManager.kt" \\
  "${PKG_DIR}/sftp/SFTPManager.kt" \\
  "app/src/main/AndroidManifest.xml"; do
  if [ ! -f "$file" ]; then
    echo "Missing: $file" >&2
    MISSING_COUNT=$((MISSING_COUNT + 1))
  fi
done
if [ "$MISSING_COUNT" -ne 0 ]; then
  echo "ERROR: $MISSING_COUNT critical files missing." >&2
  exit 1
fi
if ! { grep -q "Features" README.md && grep -q "Installation" README.md; }; then
  echo "ERROR: README.md is incomplete (needs Features and Installation sections)." >&2
  exit 1
fi
'''
}

pipeline {
    agent none

    triggers {
        // Mirrors devel.yml's daily schedule and security.yml's weekly run;
        // push/tag triggers are configured on the Jenkins job itself (SCM webhook).
        cron('17 4 * * *\n0 6 * * 1')
    }

    options {
        // A newer build of the same job cancels the in-flight one
        disableConcurrentBuilds(abortPrevious: true)
    }

    environment {
        // Derived from the job's build tag, never a hardcoded org/project path
        BUILD_IMAGE = 'casjaysdev/android@sha256:40a926d7959f6bcaa635a6c4de2ede01f17071d8104af77723968522484b604e'
        TRUFFLEHOG_IMAGE = 'trufflesecurity/trufflehog@sha256:1cec88f18ca39e26e04e61fe9d886c9c4e5f2fc0ba4f2ed185cac0722bd8a076'
        // Captured once per run (AI.md PART 13); Gradle derives versionCode from it
        BUILD_EPOCH = "${(long) (System.currentTimeMillis() / 1000)}"
    }

    stages {
        stage('Gates') {
            parallel {
                stage('Toolchain Gates') {
                    stages {
                        stage('Build') {
                            agent {
                                docker {
                                    image "${env.BUILD_IMAGE}"
                                    args projectTempDockerArgs()
                                }
                            }
                            steps {
                                sh 'chmod +x gradlew'
                                sh(prelude() + '''gw kspDebugKotlin compileDebugKotlin processDebugResources --no-daemon
''')
                            }
                        }

                        stage('Test') {
                            agent {
                                docker {
                                    image "${env.BUILD_IMAGE}"
                                    args projectTempDockerArgs()
                                }
                            }
                            steps {
                                sh 'chmod +x gradlew'
                                sh(prelude() + '''gw lintDebug ktlintCheck testDebugUnitTest processDebugResources --no-daemon
bash scripts/test-release-notes.sh
bash scripts/test-project-temp.sh
''')
                                sh(prelude() + validateShell())
                            }
                        }

                        stage('Dependency Check') {
                            when {
                                triggeredBy 'TimerTrigger'
                            }
                            agent {
                                docker {
                                    image "${env.BUILD_IMAGE}"
                                    args projectTempDockerArgs()
                                }
                            }
                            steps {
                                sh 'git config --global --add safe.directory "$WORKSPACE"'
                                sh 'chmod +x gradlew'
                                sh(prelude() + '''if [ -z "${NVD_API_KEY:-}" ]; then
  echo "DependencyCheck skipped: NVD_API_KEY is not set"
else
  gw dependencyCheckAggregate --no-daemon
fi
''')
                            }
                        }
                    }

                stage('Security') {
                    agent {
                        docker {
                            image "${env.TRUFFLEHOG_IMAGE}"
                            args '--entrypoint=""'
                        }
                    }
                    steps {
                        sh '''
                            if [ -z "${GIT_PREVIOUS_COMMIT:-}" ]; then
                                trufflehog git file://. --results=verified --exclude-paths=.github/trufflehog-exclude.txt --fail
                            else
                                trufflehog git file://. --since-commit HEAD~1 --results=verified,unknown --exclude-paths=.github/trufflehog-exclude.txt --fail
                            fi
                        '''
                    }
                }
            }
        }

        stage('Devel') {
            when {
                branch 'main'
            }
            agent {
                docker {
                    image "${env.BUILD_IMAGE}"
                    args projectTempDockerArgs()
                }
            }
            environment {
                KEYSTORE_BASE64 = credentials('KEYSTORE_BASE64')
                KEYSTORE_PASSWORD = credentials('KEYSTORE_PASSWORD')
                RELEASE_TOKEN = credentials('RELEASE_TOKEN')
            }
            steps {
                sh 'git config --global --add safe.directory "$WORKSPACE"'
                sh 'chmod +x gradlew'
                sh(prelude() + keystoreShell() + nativeShell() + '''COMMIT_HASH="$(git rev-parse --short=7 HEAD)"
export VERSION="$COMMIT_HASH" SOURCE_DATE_EPOCH="$BUILD_EPOCH"
gw assembleDevel --no-daemon
gw :app:cyclonedxBom --no-daemon
''' + stageShell('devel') + '''NOTES_HEADING="Devel Build ${COMMIT_HASH}"
NOTES_INTRO="This is a devel/testing build, not for production use. It replaces the previous devel build."
CL_VERSION=""
''' + notesShell() + '''# Rolling release: delete + recreate as the final step, after the build and staging succeeded
REL_TAG=devel
REL_TITLE="Devel Build ${COMMIT_HASH}"
REL_FLAG=--prerelease
REL_PRE=true
REL_REPLACE=true
''' + publishShell())
                // No provenance-attestation step - GitHub-only (AI.md PART 13).
            }
        }

        stage('Beta') {
            when {
                tag pattern: '^(([0-9]{14})|([vV]?[0-9]+\\.[0-9]+\\.[0-9]+))-beta$', comparator: 'REGEXP'
            }
            agent {
                docker {
                    image "${env.BUILD_IMAGE}"
                    args projectTempDockerArgs()
                }
            }
            environment {
                KEYSTORE_BASE64 = credentials('KEYSTORE_BASE64')
                KEYSTORE_PASSWORD = credentials('KEYSTORE_PASSWORD')
                RELEASE_TOKEN = credentials('RELEASE_TOKEN')
            }
            steps {
                sh 'git config --global --add safe.directory "$WORKSPACE"'
                sh 'chmod +x gradlew'
                sh(prelude() + '''if [ -z "${TAG_NAME:-}" ]; then
  TAG_NAME="$(git describe --tags --exact-match)"
fi
if ! printf '%s' "$TAG_NAME" | grep -Eq '^([0-9]{14}|[vV]?[0-9]+\\.[0-9]+\\.[0-9]+)-beta$'; then
  echo "ERROR: the tag $TAG_NAME is not a beta tag. Delete it and push YYYYMMDDHHMMSS-beta or MAJOR.MINOR.PATCH-beta (an optional leading v or V is allowed)." >&2
  exit 1
fi
''' + keystoreShell() + nativeShell() + '''export VERSION="${TAG_NAME#[vV]}" SOURCE_DATE_EPOCH="$BUILD_EPOCH"
gw assembleRelease --no-daemon
gw :app:cyclonedxBom --no-daemon
''' + stageShell('release') + '''NOTES_HEADING="${TAG_NAME} - Beta Release"
NOTES_INTRO="Beta build for testing, expect rough edges. Use stable releases for production."
CL_VERSION=""
''' + notesShell() + '''REL_TAG="$TAG_NAME"
REL_TITLE="$TAG_NAME"
REL_FLAG=--prerelease
REL_PRE=true
REL_REPLACE=false
''' + publishShell())
                // No provenance-attestation step - GitHub-only (AI.md PART 13).
            }
        }

        stage('Release') {
            when {
                tag pattern: '^[vV]?[0-9]+\\.[0-9]+\\.[0-9]+$', comparator: 'REGEXP'
            }
            agent {
                docker {
                    image "${env.BUILD_IMAGE}"
                    args projectTempDockerArgs()
                }
            }
            environment {
                KEYSTORE_BASE64 = credentials('KEYSTORE_BASE64')
                KEYSTORE_PASSWORD = credentials('KEYSTORE_PASSWORD')
                RELEASE_TOKEN = credentials('RELEASE_TOKEN')
            }
            steps {
                sh 'git config --global --add safe.directory "$WORKSPACE"'
                sh 'chmod +x gradlew'
                sh(prelude() + '''if [ -z "${TAG_NAME:-}" ]; then
  TAG_NAME="$(git describe --tags --exact-match)"
fi
if printf '%s' "$TAG_NAME" | LC_ALL=C grep -q '[[:space:][:cntrl:]]'; then
  echo "ERROR: the tag name contains whitespace or control characters. Delete the tag and push a clean vX.Y.Z tag." >&2
  exit 1
fi
if ! printf '%s' "$TAG_NAME" | grep -Eq '^[vV]?[0-9]+\\.[0-9]+\\.[0-9]+$'; then
  echo "ERROR: the tag $TAG_NAME is not a stable release tag. Delete it and push MAJOR.MINOR.PATCH with an optional leading v or V (a -beta tag is released by the Beta stage)." >&2
  exit 1
fi
''' + keystoreShell() + '''gw ktlintCheck lintDebug test --no-daemon
# Aggregate, not Analyze - see AI.md PART 12; CVSS >= 7.0 fails; suppressions
# read from the shared .github/dependency-check-suppressions.xml path.
if [ -z "${NVD_API_KEY:-}" ]; then
  echo "DependencyCheck skipped: NVD_API_KEY is not set"
else
  gw dependencyCheckAggregate --no-daemon
fi
gw jacocoTestReport jacocoTestCoverageVerification --no-daemon
''' + nativeShell() + '''VERSION="${TAG_NAME#[vV]}"
export VERSION SOURCE_DATE_EPOCH="$BUILD_EPOCH" RELEASE_BUILD=true
gw assembleRelease --no-daemon
BUILD_EPOCH="$(git log -1 --format=%ct "$TAG_NAME")" SOURCE_DATE_EPOCH="$(git log -1 --format=%ct "$TAG_NAME")" gw assembleFdroidRelease --no-daemon
gw :app:cyclonedxBom --no-daemon
''' + stageShell('release') + '''NOTES_HEADING="$VERSION"
NOTES_INTRO=""
CL_VERSION="$VERSION"
''' + notesShell() + '''REL_TAG="$TAG_NAME"
REL_TITLE="$TAG_NAME"
REL_FLAG=--latest
REL_PRE=false
REL_REPLACE=true
''' + publishShell())
                // No provenance-attestation step - GitHub-only (AI.md PART 13).
            }
        }
    }
}
