#!/data/data/com.termux/files/usr/bin/sh
# update-orion-apk.sh - install a verified Stellar Orion APK on Android.
#
# Verifies the APK digest (local mode), package ID, signer fingerprint,
# and CI attestation, then requests the normal Android installer. Android
# asks the user to confirm the install on screen.

set -eu

REPO="dnouri/Orion"
HOST="github.com"
WORKFLOW="build.yml"
WORKFLOW_PATH=".github/workflows/build.yml"
SIGNED_ARTIFACT="stellar-orion-native-apk"
PKG="com.stellarorion.strategy"
STAGE_DIR=""

usage() {
    cat <<'EOF'
Usage:
  update-orion-apk.sh <apk-file>
  update-orion-apk.sh --ci <full 40-character commit SHA>

Both modes request the normal Android installer, and you confirm the install
on screen. On any verification failure the script exits nonzero without
requesting the installer. It never uninstalls an app, grants runtime
permissions, downgrades, or copies the APK to shared Downloads.

Staging:
  Each run stages a private copy of the APK in a fresh, unpredictable
directory under $HOME/apps/orion and verifies that copy, so the bytes
Android later opens are the bytes that were checked. The staged file is
kept after the install request, because Android opens it by path once
the installer runs. This relies on $HOME being Termux's app-private
home; the script requires $HOME and the staging path to resolve to
exactly their stated paths, so a symlinked home, staging directory, or
parent component (for example, a link into shared storage) is rejected
before anything is copied. Staging directories older than a day are
removed before the next run stages its APK.

Local APK:
  ORION_APK_SHA256          required. Expected SHA-256 of the APK file,
                            64 hex characters.
  ORION_SIGNER_CERT_SHA256  required. Expected SHA-256 of the signer
                            certificate, 64 hex characters.
  Verifies the file digest, the package ID com.stellarorion.strategy,
  and exactly one signer with the pinned fingerprint.

CI (--ci):
  ORION_SIGNER_CERT_SHA256  required, as above.
  Downloads the signed artifact "stellar-orion-native-apk" from the
  successful workflow_dispatch run of .github/workflows/build.yml at the
  given commit in dnouri/Orion. Verifies the GitHub artifact attestation
  (host, repository, signer workflow, commit), the package ID, and the
  signer.

Tools (Termux):
  pkg install termux-tools apksigner aapt coreutils
  For --ci also: pkg install gh jq, then gh auth login.

If an installed version has a different signer, Android rejects the
update and keeps the installed app and its data.
EOF
}

die() {
    if [ -n "$STAGE_DIR" ]; then
        rm -rf "$STAGE_DIR"
    fi
    echo "error: $*" >&2
    exit 1
}

require_tool() {
    command -v "$1" >/dev/null 2>&1 || die "$1 is required ($2)"
}

# Print $1 lowercased after checking it is exactly $2 hex characters.
normalize_hex() {
    case "$1" in
        "" | *[!0-9a-fA-F]*) die "$3 must be $2 hexadecimal characters" ;;
    esac
    [ "${#1}" -eq "$2" ] || die "$3 must be exactly $2 hexadecimal characters"
    printf '%s' "$1" | tr '[:upper:]' '[:lower:]'
}

case "${1:-}" in
    -h | --help)
        usage
        exit 0
        ;;
    --ci)
        [ "$#" -eq 2 ] || { echo "error: --ci needs one full 40-character commit SHA" >&2; usage >&2; exit 2; }
        MODE=ci
        COMMIT=$(normalize_hex "$2" 40 "commit SHA")
        ;;
    "")
        usage >&2
        exit 2
        ;;
    -*)
        usage >&2
        exit 2
        ;;
    *)
        [ "$#" -eq 1 ] || { usage >&2; exit 2; }
        MODE=local
        SRC=$1
        ;;
esac

[ -n "${ORION_SIGNER_CERT_SHA256:-}" ] || die "ORION_SIGNER_CERT_SHA256 (64 hex characters) is required"
SIGNER=$(normalize_hex "$ORION_SIGNER_CERT_SHA256" 64 "ORION_SIGNER_CERT_SHA256")

if [ "$MODE" = local ]; then
    [ -n "${ORION_APK_SHA256:-}" ] || die "ORION_APK_SHA256 (64 hex characters) is required for a local APK install"
    APK_SHA256=$(normalize_hex "$ORION_APK_SHA256" 64 "ORION_APK_SHA256")
fi

require_tool termux-open "pkg install termux-tools"
require_tool apksigner "pkg install apksigner"
require_tool aapt "pkg install aapt"
require_tool sha256sum "pkg install coreutils"

if [ "$MODE" = ci ]; then
    require_tool gh "pkg install gh"
    require_tool jq "pkg install jq"

    runs=$(gh run list --repo "$HOST/$REPO" --workflow "$WORKFLOW" --event workflow_dispatch \
        --status success --commit "$COMMIT" --limit 20 --json databaseId,headSha) \
        || die "gh run list failed for $REPO (gh auth login?)"
    run_id=$(printf '%s\n' "$runs" | jq -r --arg commit "$COMMIT" \
        '[.[] | select(.headSha == $commit)] | max_by(.databaseId) | .databaseId // empty') \
        || die "could not read the run list for commit $COMMIT"
    [ -n "$run_id" ] || die "no successful workflow_dispatch run of $WORKFLOW_PATH at commit $COMMIT in $REPO"

    TMP=$(mktemp -d)
    trap 'rm -rf "$TMP"' EXIT
    gh run download "$run_id" --repo "$HOST/$REPO" --name "$SIGNED_ARTIFACT" --dir "$TMP" \
        || die "could not download artifact $SIGNED_ARTIFACT from run $run_id"

    found=0
    for f in "$TMP"/*; do
        [ -f "$f" ] || continue
        found=$((found + 1))
        SRC=$f
    done
    [ "$found" -eq 1 ] || die "expected exactly one APK in the artifact, found $found"
    case "$SRC" in
        *.apk) ;;
        *) die "$(basename "$SRC") from the artifact is not an APK" ;;
    esac
    echo "==> Downloaded $SIGNED_ARTIFACT from run $run_id (commit $COMMIT)"
else
    [ -f "$SRC" ] || die "$SRC is not a regular file"
fi

resolved_home=$(cd "$HOME" && pwd -P) || die "could not resolve \$HOME to a real directory"
[ "$resolved_home" = "$HOME" ] || die "\$HOME resolves to $resolved_home, not to itself; refusing a redirected staging root"
STAGE_PARENT="$HOME/apps/orion"
for directory in "$HOME/apps" "$STAGE_PARENT"; do
    if [ -L "$directory" ]; then
        die "the staging path $directory resolves to $(readlink "$directory"); refusing to stage through a symlinked path"
    fi
    if [ ! -e "$directory" ]; then
        mkdir "$directory" 2>/dev/null || [ -e "$directory" ] || die "could not create the staging directory $directory"
    fi
    resolved_dir=$(cd "$directory" && pwd -P) || die "could not resolve the staging directory $directory"
    [ "$resolved_dir" = "$directory" ] || die "the staging directory $directory resolves to $resolved_dir; refusing to stage through a symlinked path"
done
# Android may still be reading a staged file from an install prompt opened
# earlier today, so only remove staging directories older than a day.
LC_ALL=C find "$STAGE_PARENT" -mindepth 1 -maxdepth 1 -type d \
    -name 'orion.??????????' ! -name 'orion.*[!A-Za-z0-9]*' \
    -mtime +0 -exec rm -rf {} \; 2>/dev/null || true
STAGE_DIR=$(mktemp --directory "$STAGE_PARENT/orion.XXXXXXXXXX") || die "could not allocate a private staging directory in $STAGE_PARENT"
STAGED_APK="$STAGE_DIR/orion.apk"
cp "$SRC" "$STAGED_APK" || die "could not stage the APK at $STAGED_APK"
chmod 600 "$STAGED_APK" || die "could not make the staged APK private at $STAGED_APK"
echo "==> Staged: $STAGED_APK"

if [ "$MODE" = local ]; then
    actual=$(sha256sum "$STAGED_APK" | cut -d' ' -f1)
    [ "$actual" = "$APK_SHA256" ] || die "APK digest mismatch: expected $APK_SHA256, got $actual"
    echo "==> Digest verified"
fi

badging=$(aapt dump badging "$STAGED_APK" 2>/dev/null) || die "aapt failed to read the package ID from $STAGED_APK"
package=$(printf '%s\n' "$badging" | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -n 1)
[ "$package" = "$PKG" ] || die "package mismatch: expected $PKG, got ${package:-<none>}"
echo "==> Package verified: $PKG"

certs=$(apksigner verify --print-certs "$STAGED_APK" 2>&1) || die "apksigner rejected $STAGED_APK"
# Only "Signer #N" lines count; a source stamp prints its own digest line.
# grep -c prints 0 and exits 1 when nothing matches; the check below handles 0.
signer_count=$(printf '%s\n' "$certs" | grep -c '^Signer #[0-9][0-9]* certificate SHA-256 digest:') || true
[ "$signer_count" -eq 1 ] || die "expected exactly one signer, found $signer_count"
actual_signer=$(printf '%s\n' "$certs" | sed -n 's/^Signer #[0-9][0-9]* certificate SHA-256 digest: //p' | head -n 1 | tr '[:upper:]' '[:lower:]')
[ "$actual_signer" = "$SIGNER" ] || die "signer fingerprint mismatch: expected $SIGNER, got $actual_signer"
echo "==> Signer verified (one signer, pinned fingerprint)"

if [ "$MODE" = ci ]; then
    gh attestation verify "$STAGED_APK" --repo "$REPO" --hostname "$HOST" \
        --signer-workflow "$HOST/$REPO/$WORKFLOW_PATH" --source-digest "$COMMIT" \
        || die "artifact attestation verification failed for commit $COMMIT"
    echo "==> Attestation verified (host, repository, signer workflow, commit)"
fi

termux-open --content-type application/vnd.android.package-archive "$STAGED_APK" \
    || die "could not request the Android installer: allow Termux to install unknown apps, then run the script again"
echo "==> Installer requested. Confirm the install on screen."
