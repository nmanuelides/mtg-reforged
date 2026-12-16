#!/bin/bash
# Publishes the current commit as a GitHub release from this PC: the signed APK and the Windows
# installer, in the same shape the CI used (tag build-<commit count>, title "MTG Reforged v<version>",
# notes with the "engine: <upstream> / app: <sha>" marker). The daily CI run only publishes when
# upstream Forge brings something new (an engine-only build gets a letter: 2.13.0a).
#
# Usage (Git Bash, repo clean and committed): android/release-local.sh
set -euo pipefail
cd "$(dirname "$0")/.."
REPO=nmanuelides/mtg-reforged
KEYS=~/.android-keys
log() { echo "[release] $*"; }

if [ -n "$(git status --porcelain --untracked-files=no)" ]; then log "commit your changes first"; exit 1; fi
[ -f "$KEYS/google-desktop-oauth.properties" ] || { log "missing $KEYS/google-desktop-oauth.properties (Drive backups in the .exe)"; exit 1; }

# Pull, merge Forge, then push so the release can point at this commit. Personal account only.
T=$(gh auth token --user nmanuelides)
export GH_TOKEN="$T" # gh release ... as the personal account too
H="credential.helper=!f() { echo username=nmanuelides; echo password=$T; }; f"
G=(git -c gc.auto=0 -c core.commitGraph=false -c credential.helper= -c "$H")
"${G[@]}" pull -q --no-rebase --no-edit origin master

# Merge the latest Forge like CI does: the build number (commit count) must keep growing past
# every earlier release, CI's included, or installed apps won't see the update.
git remote get-url upstream >/dev/null 2>&1 || git remote add upstream https://github.com/Card-Forge/forge.git
git fetch -q upstream master
if ! git merge -q --no-edit upstream/master; then
  git merge --abort; log "merging upstream Forge conflicts: resolve it by hand first"; exit 1
fi
"${G[@]}" push -q origin master
sha=$(git rev-parse HEAD)
engine=$(git rev-parse --short=10 upstream/master)

code=$(git rev-list --count HEAD)
last=$(gh release view -R "$REPO" --json tagName --jq .tagName 2>/dev/null | sed 's/^build-//' || true)
if [ -n "$last" ] && [ "$code" -le "$last" ]; then log "build $code is not above the latest release ($last)"; exit 1; fi
if gh release view "build-$code" -R "$REPO" >/dev/null 2>&1; then log "build-$code is already released"; exit 1; fi

# Same version letter rule as CI: a release of the same apk= number gets the next letter.
n=$(grep '^apk=' android/version.properties | cut -d= -f2 | tr -d '[:space:]')
base="$((n / 100)).$(printf '%02d' $((n % 100))).0"
title=$(gh release view -R "$REPO" --json name --jq .name 2>/dev/null || true)
latest=${title#MTG Reforged v}; latest=${latest%% *}
suffix=""
if [ "${latest%%[a-z]*}" = "$base" ]; then
  letter=${latest#"$base"}
  if [ -z "$letter" ]; then suffix=a; else suffix=$(echo "$letter" | tr 'a-y' 'b-z'); fi
fi
version="$base$suffix"
log "building v$version (build-$code, engine $engine)"

# Release signing key (gradle reads RELEASE_*; without them it falls back to the debug key).
set -a; . "$KEYS/mtg-reforged-release.properties"; set +a
export RELEASE_KEYSTORE="$KEYS/$(basename "$storeFile")" RELEASE_KEYSTORE_PASSWORD="$password" \
  RELEASE_KEY_ALIAS="$alias" RELEASE_KEY_PASSWORD="$password" APP_VERSION_SUFFIX="$suffix"

rm -f "android/dist/mtg-reforged-v$version.apk" "android/dist/mtg-reforged-v$version-windows.exe"
(cd android && ./gradlew -q :app:assembleRelease :desktop:createReleaseDistributable :desktop:packageReleaseExe)
apk="android/dist/mtg-reforged-v$version.apk"
exe="android/dist/mtg-reforged-v$version-windows.exe"
[ -f "$apk" ] && [ -f "$exe" ] || { log "build output missing"; exit 1; }

# Installed apps only update over an APK signed with the same key.
sdk=$(sed -n 's/^sdk.dir=//p' android/local.properties)
signer=$("$sdk/build-tools/$(ls "$sdk/build-tools" | tail -1)/apksigner.bat" verify --print-certs "$apk" | sed -n 's/.*SHA-256 digest: //p' | head -1)
expected=$(tr -d '[:space:]' < android/release-cert.sha256)
[ "$signer" = "$expected" ] || { log "APK signed with the wrong key ($signer)"; exit 1; }

# Boots the engine without a window, in a throwaway data folder.
smoke=$(mktemp -d)
(cd "android/desktop/build/compose/binaries/main-release/app/MTG Reforged" &&
  LOCALAPPDATA="$(cygpath -w "$smoke")" ./"MTG Reforged.exe" --smoke-test) ||
  { cat "$smoke/MTG Reforged Data/log.txt" 2>/dev/null; log "smoke test failed"; exit 1; }
rm -rf "$smoke"

gh release create "build-$code" "$apk" "$exe" -R "$REPO" --target "$sha" --latest \
  --title "MTG Reforged v$version" \
  --notes "Built and published from the developer's PC.

engine: $engine / app: $sha"
log "published v$version: $(gh release view "build-$code" -R "$REPO" --json url --jq .url)"
