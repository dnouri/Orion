#!/usr/bin/env bash
# Behavior tests for scripts/update-orion-apk.sh.
#
# Runs the installer against mocked boundaries (gh, apksigner, aapt,
# termux-open) with a sandboxed HOME, so no real device, network, or
# Android tool is needed. The mocks record what they were called with;
# the tests assert exit codes, output, the calls the boundaries saw, and
# the files the script left behind.
#
# Set ORION_SCRIPT_UNDER_TEST to run the suite against another copy of
# the script, for example the pre-fix version.

set -u

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT_UNDER_TEST="${ORION_SCRIPT_UNDER_TEST:-$HERE/../update-orion-apk.sh}"
MOCKS="$HERE/mocks"
REAL_PATH="$PATH"

GOOD_SIGNER="e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
BAD_SIGNER="0000000000000000000000000000000000000000000000000000000000000000"
GOOD_COMMIT="a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8a9b0"
OTHER_COMMIT="b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8a9b0c1"
FIXTURE_CONTENT="orion-test-apk-fixture"

chmod +x "$MOCKS"/* 2>/dev/null || true

pass=0
fail=0
RUN_ROOT="$(mktemp -d)"
trap 'rm -rf "$RUN_ROOT"' EXIT
sb_count=0
SB=""
OUT=""
EXIT=0
FIXTURE_SHA=""

report_pass() {
  pass=$((pass + 1))
  printf 'ok %d - %s\n' "$pass" "$1"
}

report_fail() {
  fail=$((fail + 1))
  printf 'not ok %d - %s\n' "$((pass + fail))" "$1"
}

out_has() {
  printf '%s\n' "$OUT" | grep -qF -- "$1"
}

# A fresh sandbox per test: private HOME, mock log dir, mock defaults.
sandbox() {
  sb_count=$((sb_count + 1))
  SB="$RUN_ROOT/sandbox-$sb_count"
  mkdir -p "$SB/home/apps/orion" "$SB/home/storage/downloads" "$SB/logs"
  export HOME="$SB/home"
  export MOCK_LOG="$SB/logs"
  export PATH="$MOCKS:$REAL_PATH"
  unset ORION_APK_SHA256 ORION_SIGNER_CERT_SHA256
  export MOCK_APKSIGNER_CERT_SHA256="$GOOD_SIGNER"
  export MOCK_APKSIGNER_SIGNERS=1
  export MOCK_APKSIGNER_EXIT=0
  export MOCK_AAPT_PACKAGE="com.stellarorion.strategy"
  export MOCK_AAPT_EXIT=0
  export MOCK_TERMUX_OPEN_EXIT=0
  export MOCK_GH_RUN_LIST_JSON="[]"
  export MOCK_GH_RUN_LIST_EXIT=0
  export MOCK_GH_RUN_DOWNLOAD_EXIT=0
  export MOCK_GH_RUN_DOWNLOAD_APKS=""
  export MOCK_GH_ATTESTATION_EXIT=0
  printf '%s' "$FIXTURE_CONTENT" > "$SB/fixture.apk"
  FIXTURE_SHA="$(sha256sum "$SB/fixture.apk" | cut -d' ' -f1)"
}

# A mock directory that omits one tool, for the missing-tool tests.
mocks_without() {
  local dir="$SB/mocks-without-$1" m
  mkdir -p "$dir"
  for m in gh apksigner aapt termux-open; do
    if [ "$m" != "$1" ]; then
      cp "$MOCKS/$m" "$dir/$m"
    fi
  done
  printf '%s' "$dir"
}

# A directory of real core tools without gh or jq, so the CI missing-tool
# tests cannot find them anywhere on PATH.
core_tools_dir() {
  local dir="$SB/core-tools" t
  mkdir -p "$dir"
  for t in sh rm sha256sum sed grep cut head tr mkdir cp mktemp; do
    ln -sf "$(command -v "$t")" "$dir/$t"
  done
  printf '%s' "$dir"
}

run_script() {
  OUT="$(sh "$SCRIPT_UNDER_TEST" "$@" 2>&1)"
  EXIT=$?
}

expect_exit() {
  if [ "$EXIT" -eq "$1" ]; then
    report_pass "$2"
  else
    report_fail "$2 (exit $EXIT, want $1)"
  fi
}

expect_nonzero() {
  if [ "$EXIT" -ne 0 ]; then
    report_pass "$1"
  else
    report_fail "$1 (exit 0, want nonzero)"
  fi
}

expect_out() {
  if out_has "$1"; then
    report_pass "$2"
  else
    report_fail "$2"
  fi
}

expect_out_not() {
  if out_has "$1"; then
    report_fail "$2"
  else
    report_pass "$2"
  fi
}

expect_log() {
  if [ -f "$MOCK_LOG/$1" ] && grep -qF -- "$2" "$MOCK_LOG/$1"; then
    report_pass "$3"
  else
    report_fail "$3"
  fi
}

expect_log_pattern() {
  if [ -f "$MOCK_LOG/$1" ] && grep -qE -- "$2" "$MOCK_LOG/$1"; then
    report_pass "$3"
  else
    report_fail "$3"
  fi
}

staged_apk() {
  ls "$HOME"/apps/orion/*/orion.apk 2>/dev/null | head -n 1
}

expect_staged_equals() {
  local staged
  staged="$(staged_apk)"
  if [ -n "$staged" ] && cmp -s "$1" "$staged"; then
    report_pass "$2"
  else
    report_fail "$2"
  fi
}

expect_staged_contains() {
  local staged
  staged="$(staged_apk)"
  if [ -n "$staged" ] && grep -qF -- "$1" "$staged"; then
    report_pass "$2"
  else
    report_fail "$2"
  fi
}

expect_staging_cleaned() {
  if [ -z "$(ls -A "$HOME/apps/orion" 2>/dev/null)" ]; then
    report_pass "$1"
  else
    report_fail "$1"
  fi
}

expect_staged_dir_mode() {
  local staged mode
  staged="$(staged_apk)"
  mode="$(stat -c %a "$(dirname "$staged")" 2>/dev/null)"
  if [ "$mode" = "$1" ]; then
    report_pass "$2"
  else
    report_fail "$2 (mode ${mode:-none}, want $1)"
  fi
}

expect_staged_file_mode() {
  local staged mode
  staged="$(staged_apk)"
  mode="$(stat -c %a "$staged" 2>/dev/null)"
  if [ "$mode" = "$1" ]; then
    report_pass "$2"
  else
    report_fail "$2 (mode ${mode:-none}, want $1)"
  fi
}

last_opened_path() {
  tail -n 1 "$MOCK_LOG/termux-open.log" 2>/dev/null | awk '{print $NF}'
}

expect_no_log() {
  if [ ! -f "$MOCK_LOG/$1" ]; then
    report_pass "$2"
  else
    report_fail "$2"
  fi
}

expect_downloads_empty() {
  if [ -z "$(ls -A "$HOME/storage/downloads" 2>/dev/null)" ]; then
    report_pass "$1"
  else
    report_fail "$1"
  fi
}

expect_file_absent() {
  if [ ! -e "$1" ]; then
    report_pass "$2"
  else
    report_fail "$2"
  fi
}

expect_file_present() {
  if [ -f "$1" ]; then
    report_pass "$2"
  else
    report_fail "$2"
  fi
}

expect_source_has_not() {
  if grep -qF -- "$1" "$SCRIPT_UNDER_TEST"; then
    report_fail "$2"
  else
    report_pass "$2"
  fi
}

expect_source_has() {
  if grep -qF -- "$1" "$SCRIPT_UNDER_TEST"; then
    report_pass "$2"
  else
    report_fail "$2"
  fi
}

run_ci_happy_path() {
  export MOCK_GH_RUN_LIST_JSON="[{\"databaseId\":4242,\"headSha\":\"$GOOD_COMMIT\"}]"
  export MOCK_GH_RUN_DOWNLOAD_APKS="stellar-orion-4x-native.apk"
  export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
  run_script --ci "$GOOD_COMMIT"
}

echo "script under test: $SCRIPT_UNDER_TEST"
echo

# Syntax and removal checks.

if sh -n "$SCRIPT_UNDER_TEST" 2>/dev/null; then
  report_pass "script passes sh -n"
else
  report_fail "script passes sh -n"
fi

if bash -n "$SCRIPT_UNDER_TEST" 2>/dev/null; then
  report_pass "script passes bash -n"
else
  report_fail "script passes bash -n"
fi

expect_file_absent "$HERE/../fix_install.sh" "scripts/fix_install.sh no longer exists"

# Security contract: the dangerous paths from audit findings 2 and 3 must
# not exist anywhere in the installer source.
for pattern in "pm uninstall" "pm install" "adb" "rish" "am start" "unzip" "CLEAN" "storage/downloads" " --user 0" " -g " " -d "; do
  expect_source_has_not "$pattern" "installer source has no '$pattern' path"
done
expect_source_has "termux-open --content-type" "installer opens the normal Android installer"

# Argument handling.

sandbox
run_script
expect_exit 2 "no arguments shows usage and exits 2"
expect_out "Usage" "no arguments prints the usage text"

sandbox
run_script --fancy
expect_exit 2 "unknown flag shows usage and exits 2"

sandbox
run_script "$SB/fixture.apk" extra
expect_exit 2 "extra arguments show usage and exit 2"

sandbox
run_script --ci
expect_exit 2 "--ci without a commit SHA exits 2"

sandbox
run_script --ci "abc123"
expect_nonzero "--ci with a short commit SHA fails"
expect_out "40 hexadecimal" "--ci with a short commit SHA explains the format"

sandbox
run_script --ci "$GOOD_COMMIT" extra
expect_exit 2 "--ci with an extra argument exits 2"

# Local install: the happy path.

sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_exit 0 "local install of a verified APK exits 0"
expect_out "Installer requested" "local install reports the installer was requested"
expect_out_not "FEHLER" "local install reports no German error text"
expect_log termux-open.log "application/vnd.android.package-archive" "local install opens the APK as an Android package"
expect_log_pattern termux-open.log "apps/orion/orion\\.[0-9A-Za-z]+/orion\\.apk$" "local install requests the staged APK"
expect_staged_equals "$SB/fixture.apk" "the staged APK is the verified file"
expect_staged_dir_mode 700 "the staging directory is private (0700)"
expect_staged_file_mode 600 "the staged APK is private (0600)"
expect_file_present "$(staged_apk)" "the staged APK is retained for Android to read after the request"
expect_out_not "installed" "local install does not claim the APK was installed"
expect_no_log gh.log "local install never calls gh"
expect_downloads_empty "local install copies nothing to shared Downloads"

# A source stamp is not a second signer.
sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
export MOCK_APKSIGNER_SOURCE_STAMP="$BAD_SIGNER"
run_script "$SB/fixture.apk"
expect_exit 0 "an APK with a source stamp still installs"

# Staging directories from runs earlier than a day get pruned; the current one stays.
sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_exit 0 "a first install creates a staging directory"
stale_apk="$(last_opened_path)"
stale_dir="${stale_apk%/*}"
touch -d '2 days ago' "$stale_dir"
run_script "$SB/fixture.apk"
expect_exit 0 "local install with a stale staging directory exits 0"
expect_file_absent "$stale_dir" "the stale staging directory is pruned"
expect_staged_equals "$SB/fixture.apk" "the current staged APK survives the prune"

sandbox
stage_parent="$HOME/apps/orion"
mkdir "$SB/link-target" "$stage_parent/orion.notes" "$stage_parent/orion.ABCDEFGH-J"
printf 'keep' > "$stage_parent/orion.ABCDEFGHIJ"
printf 'keep' > "$SB/link-target/marker"
ln -s "$SB/link-target" "$stage_parent/orion.0123456789"
touch -h -d '2 days ago' "$stage_parent"/orion.*
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_exit 0 "local install succeeds with aged unrelated staging entries"
expect_file_present "$stage_parent/orion.ABCDEFGHIJ" "pruning preserves aged regular files with staging names"
if [ -L "$stage_parent/orion.0123456789" ]; then
  report_pass "pruning preserves aged symlinks with staging names"
else
  report_fail "pruning preserves aged symlinks with staging names"
fi
expect_file_present "$SB/link-target/marker" "pruning leaves symlink targets alone"
if [ -d "$stage_parent/orion.notes" ] && [ -d "$stage_parent/orion.ABCDEFGH-J" ]; then
  report_pass "pruning preserves aged directories that do not match the staging name"
else
  report_fail "pruning preserves aged directories that do not match the staging name"
fi

# Each run stages in a fresh unpredictable directory, so nothing outside
# this script can pre-plant or predict the path Android will open.
sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
first_path="$(last_opened_path)"
run_script "$SB/fixture.apk"
second_path="$(last_opened_path)"
if [ -n "$first_path" ] && [ -n "$second_path" ] && [ "$first_path" != "$second_path" ]; then
  report_pass "each run stages in a fresh unpredictable directory"
else
  report_fail "each run stages in a fresh unpredictable directory"
fi
expect_file_present "$first_path" "a recent staging directory survives the next install"

sandbox
rmdir "$HOME/apps/orion" "$HOME/apps"
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_exit 0 "first install creates missing staging parents inside \$HOME"
expect_staged_equals "$SB/fixture.apk" "the verified APK is staged under the newly created parents"

# Staging privacy: termux-open canonicalizes the path it is given and
# Android re-opens the file by path after the script exits, so a symlinked
# staging path must be rejected before anything is copied or opened.
sandbox
rm -rf "$HOME/apps/orion"
ln -s "$HOME/storage/downloads" "$HOME/apps/orion"
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_nonzero "a staging directory symlinked to shared storage fails"
expect_out "resolves to" "a symlinked staging directory names the redirection"
expect_no_log termux-open.log "a symlinked staging directory never opens the installer"
expect_downloads_empty "a symlinked staging directory copies nothing through the link"

sandbox
rm -rf "$HOME/apps/orion"
mkdir -p "$SB/emulated-shared"
ln -s "$SB/emulated-shared" "$HOME/apps/orion"
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_nonzero "a staging directory redirected outside \$HOME fails"
expect_out "resolves to" "a redirected staging directory names the redirection"
expect_no_log termux-open.log "a redirected staging directory never opens the installer"
if [ -z "$(ls -A "$SB/emulated-shared" 2>/dev/null)" ]; then
  report_pass "a redirected staging directory copies nothing outside \$HOME"
else
  report_fail "a redirected staging directory copies nothing outside \$HOME"
fi

sandbox
mv "$HOME/apps" "$HOME/real-apps"
ln -s "$HOME/real-apps" "$HOME/apps"
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_nonzero "a symlinked parent of the staging directory fails"
expect_out "resolves to" "a symlinked staging parent names the redirection"
expect_no_log termux-open.log "a symlinked staging parent never opens the installer"

sandbox
mv "$HOME/apps" "$SB/saved-apps"
mkdir "$SB/outside-home"
ln -s "$SB/outside-home" "$HOME/apps"
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_nonzero "a staging parent redirected outside \$HOME fails"
expect_file_absent "$SB/outside-home/orion" "a redirected staging parent creates no directory outside \$HOME"

sandbox
mv "$SB/home" "$SB/real-home"
ln -s "$SB/real-home" "$SB/home"
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_nonzero "a symlinked HOME fails"
expect_out "resolves to" "a symlinked HOME names the redirection"
expect_no_log termux-open.log "a symlinked HOME never opens the installer"

# Local install: verification failures.

sandbox
export ORION_APK_SHA256="$BAD_SIGNER"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_nonzero "wrong digest fails"
expect_out "digest" "wrong digest names the digest"
expect_no_log termux-open.log "wrong digest never requests the installer"
expect_staging_cleaned "wrong digest removes its staging directory"
expect_downloads_empty "wrong digest copies nothing to shared Downloads"

sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
export MOCK_APKSIGNER_CERT_SHA256="$BAD_SIGNER"
run_script "$SB/fixture.apk"
expect_nonzero "wrong signer fails"
expect_out "signer" "wrong signer names the signer"
expect_no_log termux-open.log "wrong signer never opens the installer"

sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
export MOCK_APKSIGNER_SIGNERS=2
run_script "$SB/fixture.apk"
expect_nonzero "two signers fail"
expect_out "exactly one signer" "two signers name the expected count"

sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
export MOCK_APKSIGNER_EXIT=1
run_script "$SB/fixture.apk"
expect_nonzero "an APK apksigner rejects fails"
expect_out "apksigner" "an APK apksigner rejects names apksigner"

sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
export MOCK_AAPT_PACKAGE="com.example.evil"
run_script "$SB/fixture.apk"
expect_nonzero "wrong package ID fails"
expect_out "package" "wrong package ID names the package"
expect_no_log termux-open.log "wrong package ID never opens the installer"

sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
export MOCK_AAPT_EXIT=1
run_script "$SB/fixture.apk"
expect_nonzero "an unreadable package ID fails closed"
expect_out "aapt failed" "an aapt failure names the tool"

# Local install: missing or malformed expectations.

sandbox
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_nonzero "missing ORION_APK_SHA256 fails"
expect_out "ORION_APK_SHA256" "missing ORION_APK_SHA256 names the variable"
expect_no_log termux-open.log "missing ORION_APK_SHA256 never opens the installer"

sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
run_script "$SB/fixture.apk"
expect_nonzero "missing ORION_SIGNER_CERT_SHA256 fails"
expect_out "ORION_SIGNER_CERT_SHA256" "missing ORION_SIGNER_CERT_SHA256 names the variable"

sandbox
export ORION_APK_SHA256="abcd"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_nonzero "malformed ORION_APK_SHA256 fails"
expect_out "64 hexadecimal" "malformed ORION_APK_SHA256 names the format"

sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="nothex"
run_script "$SB/fixture.apk"
expect_nonzero "malformed ORION_SIGNER_CERT_SHA256 fails"
expect_out "64 hexadecimal" "malformed ORION_SIGNER_CERT_SHA256 names the format"

sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/missing.apk"
expect_nonzero "a missing APK file fails"
expect_out "regular file" "a missing APK file names the requirement"

# Local install: missing tools fail closed.

sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
export PATH="$(mocks_without apksigner):$REAL_PATH"
run_script "$SB/fixture.apk"
expect_nonzero "missing apksigner fails"
expect_out "apksigner is required" "missing apksigner names the tool"

sandbox
export PATH="$(mocks_without termux-open):$REAL_PATH"
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script "$SB/fixture.apk"
expect_nonzero "missing termux-open fails"
expect_out "termux-open is required" "missing termux-open names the tool"

# Installer failure: nonzero exit, no success text, no shared Downloads.

sandbox
export ORION_APK_SHA256="$FIXTURE_SHA"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
export MOCK_TERMUX_OPEN_EXIT=1
run_script "$SB/fixture.apk"
expect_nonzero "installer failure exits nonzero"
expect_out_not "Installer requested" "installer failure prints no success text"
expect_downloads_empty "installer failure copies nothing to shared Downloads"

# CI install: the happy path.

sandbox
run_ci_happy_path
expect_exit 0 "CI install of an attested APK exits 0"
expect_out "Installer requested" "CI install reports the installer was requested"
expect_log_pattern termux-open.log "apps/orion/orion\\.[0-9A-Za-z]+/orion\\.apk$" "CI install requests the staged APK"
expect_staged_contains "gh-artifact-apk" "the staged APK is the downloaded artifact"
expect_log gh.log "--repo github.com/dnouri/Orion" "CI queries only github.com/dnouri/Orion"
expect_log gh.log "--workflow build.yml" "CI queries the build workflow"
expect_log gh.log "--event workflow_dispatch" "CI selects only workflow_dispatch runs"
expect_log gh.log "--status success" "CI selects only successful runs"
expect_log gh.log "--commit $GOOD_COMMIT" "CI filters runs by the exact commit"
expect_log gh.log "--name stellar-orion-native-apk" "CI downloads only the signed artifact"
expect_log gh.log "--source-digest $GOOD_COMMIT" "attestation verification binds the commit"
expect_log gh.log "--hostname github.com" "attestation verification pins the host"
expect_log gh.log "--signer-workflow github.com/dnouri/Orion/.github/workflows/build.yml" "attestation verification binds the signer workflow"
expect_log_pattern gh.log "attestation verify .*orion\\.[0-9A-Za-z]+/orion\\.apk" "attestation verifies the APK that gets installed"
expect_downloads_empty "CI install copies nothing to shared Downloads"

# CI install: rejected commits and failed provenance.

sandbox
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script --ci "$GOOD_COMMIT"
expect_nonzero "a commit with no dispatch run fails"
expect_out "workflow_dispatch" "a commit with no dispatch run names the requirement"

sandbox
export MOCK_GH_RUN_LIST_JSON="[{\"databaseId\":4242,\"headSha\":\"$OTHER_COMMIT\"}]"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script --ci "$GOOD_COMMIT"
expect_nonzero "a run at a different commit is not used"
expect_out "workflow_dispatch" "a run at a different commit names the requirement"

sandbox
export MOCK_GH_RUN_LIST_EXIT=1
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script --ci "$GOOD_COMMIT"
expect_nonzero "a failing run list query fails"
expect_out "gh run list" "a failing run list query names the command"

sandbox
export MOCK_GH_RUN_LIST_JSON="[{\"databaseId\":4242,\"headSha\":\"$GOOD_COMMIT\"}]"
export MOCK_GH_RUN_DOWNLOAD_EXIT=1
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script --ci "$GOOD_COMMIT"
expect_nonzero "a failing artifact download fails"
expect_out "artifact" "a failing artifact download names the artifact"

sandbox
export MOCK_GH_RUN_LIST_JSON="[{\"databaseId\":4242,\"headSha\":\"$GOOD_COMMIT\"}]"
export MOCK_GH_RUN_DOWNLOAD_APKS="one.apk two.apk"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script --ci "$GOOD_COMMIT"
expect_nonzero "an ambiguous artifact fails"
expect_out "exactly one APK" "an ambiguous artifact names the expected count"
expect_no_log termux-open.log "an ambiguous artifact never opens the installer"

sandbox
export MOCK_GH_RUN_LIST_JSON="[{\"databaseId\":4242,\"headSha\":\"$GOOD_COMMIT\"}]"
export MOCK_GH_RUN_DOWNLOAD_APKS="readme.txt"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script --ci "$GOOD_COMMIT"
expect_nonzero "a single non-APK artifact file fails"
expect_out "not an APK" "a non-APK artifact file names the problem"

sandbox
export MOCK_GH_RUN_DOWNLOAD_APKS=""
export MOCK_GH_RUN_LIST_JSON="[{\"databaseId\":4242,\"headSha\":\"$GOOD_COMMIT\"}]"
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
run_script --ci "$GOOD_COMMIT"
expect_nonzero "an artifact without an APK fails"
expect_out "exactly one APK" "an artifact without an APK names the expected count"

sandbox
export MOCK_GH_ATTESTATION_EXIT=1
run_ci_happy_path
expect_nonzero "failed attestation verification fails"
expect_out "attestation" "failed attestation verification names the attestation"
expect_no_log termux-open.log "failed attestation verification never requests the installer"
expect_staging_cleaned "failed attestation removes its staging directory"
expect_downloads_empty "failed attestation verification copies nothing to shared Downloads"

sandbox
export MOCK_GH_RUN_LIST_JSON="[{\"databaseId\":4242,\"headSha\":\"$GOOD_COMMIT\"}]"
export MOCK_GH_RUN_DOWNLOAD_APKS="stellar-orion-4x-native.apk"
run_script --ci "$GOOD_COMMIT"
expect_nonzero "missing ORION_SIGNER_CERT_SHA256 fails in CI mode"
expect_out "ORION_SIGNER_CERT_SHA256" "missing signer pin in CI mode names the variable"

# CI install: missing tools fail closed.

sandbox
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
export PATH="$(mocks_without gh):$(core_tools_dir)"
run_script --ci "$GOOD_COMMIT"
expect_nonzero "missing gh fails"
expect_out "gh is required" "missing gh names the tool"

sandbox
export ORION_SIGNER_CERT_SHA256="$GOOD_SIGNER"
export PATH="$MOCKS:$(core_tools_dir)"
run_script --ci "$GOOD_COMMIT"
expect_nonzero "missing jq fails"
expect_out "jq is required" "missing jq names the tool"

echo
echo "passed: $pass, failed: $fail"
[ "$fail" -eq 0 ]
