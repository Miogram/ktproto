#!/usr/bin/env bash
# builds the public mirror of ktproto: the tree at a ref without private material and comments,
# with LICENSE, NOTICE and a public README, one commit per release.
# see scripts/README-mirror.md
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/.." && pwd)
ref=HEAD
out="$repo/../ktproto-public"
version=""
docs_url=""
skip_build=0
gradle=${MIRROR_GRADLE:-./gradlew}

usage() {
  cat <<EOF
usage: scripts/publish-mirror.sh [--ref REF] [--out DIR] [--version X.Y.Z] [--docs-url URL] [--skip-build]
  --ref         the commit of this repository to publish (default HEAD)
  --out         the mirror repository, created on the first run (default ../ktproto-public)
  --version     the release, the commit message is "Update to X.Y.Z", "Initial commit" for the first
                (default: version in gradle.properties at the ref)
  --docs-url    the documentation site the README links (default: ktproto.docs.url in gradle.properties at the ref)
  --skip-build  no verification build of the mirror
environment: MIRROR_GRADLE runs gradle instead of ./gradlew (same arguments, run in the mirror)
EOF
}

die() { echo "publish-mirror: $*" >&2; exit 1; }
step() { printf '\n== %s\n' "$*"; }
tool() { python3 "$here/mirror_tool.py" "$@"; }
prop() { sed -n "s/^$1=//p" "$tree/gradle.properties" | head -n1; }

while [ $# -gt 0 ]; do
  case "$1" in
    --ref) ref=${2:?}; shift 2 ;;
    --out) out=${2:?}; shift 2 ;;
    --version) version=${2:?}; shift 2 ;;
    --docs-url) docs_url=${2:?}; shift 2 ;;
    --skip-build) skip_build=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; die "unknown argument $1" ;;
  esac
done

work=$(mktemp -d "${TMPDIR:-/tmp}/ktproto-mirror.XXXXXX")
mirror_props=""
synced=""
created=""
cleanup() {
  status=$?
  rm -rf "$work"
  if [ -n "$mirror_props" ]; then rm -f "$mirror_props"; fi
  if [ -n "$synced" ] && [ "$status" != 0 ]; then
    if git -C "$out" rev-parse --quiet --verify HEAD >/dev/null; then
      git -C "$out" reset --quiet --hard HEAD
      git -C "$out" clean --quiet -fd
      echo "publish-mirror: $out restored to its last release" >&2
    elif [ -n "$created" ]; then
      rm -rf "$out"
      echo "publish-mirror: removed the new $out" >&2
    fi
  fi
}
trap cleanup EXIT
trap 'exit 130' INT TERM

step "stripper self test"
tool selftest

commit=$(git -C "$repo" rev-parse --verify "$ref^{commit}") || die "no commit $ref"
tree="$work/tree"
mkdir -p "$tree"
git -C "$repo" archive "$commit" | tar -x -C "$tree"
echo "  exported $(git -C "$repo" rev-parse --short "$commit") ($(find "$tree" -type f | wc -l | tr -d ' ') files)"

version=${version:-$(prop version)}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "no version X.Y.Z (got '$version'), pass --version"
docs_url=${docs_url:-$(prop ktproto.docs.url)}
[[ "$docs_url" =~ ^https?://[^[:space:]]+$ ]] || die "no documentation url (got '$docs_url'), set ktproto.docs.url in gradle.properties or pass --docs-url"
layer=$(sed -n 's|^// LAYER \([0-9]*\)$|\1|p' "$tree/schema/api.tl" | head -n1)
[ -n "$layer" ] || die "no // LAYER line in schema/api.tl"
grep -q "GNU GENERAL PUBLIC LICENSE" "$tree/LICENSE" 2>/dev/null && grep -q "Version 3, 29 June 2007" "$tree/LICENSE" \
  || die "no GNU GPL version 3 LICENSE at $ref"
echo "  version $version, layer $layer, docs $docs_url"

if [ "$skip_build" = 0 ]; then
  sdk=$(sed -n 's/^sdk\.dir=//p' "$repo/local.properties" 2>/dev/null | head -n1)
  sdk=${sdk:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}}
  [ -n "$sdk" ] && [ -d "$sdk" ] || die "no android sdk for the verification build: sdk.dir in local.properties or ANDROID_HOME (or --skip-build)"
fi

step "private material"
tool prune "$tree" "$here/mirror-exclude.txt"
while IFS= read -r path; do
  [ -d "$tree/${path//://}" ] || die "settings.gradle.kts includes :$path, which the mirror leaves out"
done < <(sed -nE 's/^include\(":([^"]+)"\)$/\1/p' "$tree/settings.gradle.kts")

step "forgejo address"
sed -i.bak '/^ktproto\.forgejo\.url=/d' "$tree/gradle.properties" && rm -f "$tree/gradle.properties.bak"
echo "  ktproto.forgejo.url left out of gradle.properties (a lan address)"

step "comments"
tool strip "$tree"

step "license, notice, readme"
author=$(git -C "$repo" config user.name) || die "no user.name in $repo"
email=$(git -C "$repo" config user.email) || die "no user.email in $repo"
year=$(git -C "$repo" show -s --format=%cd --date=format:%Y "$commit")
tool fill "$here/mirror/README.md" "$tree/README.md" "VERSION=$version" "LAYER=$layer" "DOCS_URL=$docs_url"
tool fill "$here/mirror/NOTICE" "$tree/NOTICE" "YEAR=$year" "AUTHOR=$author"

step "secret scan"
tool scan "$tree" --values "$repo/local.properties" "$HOME/.gradle/gradle.properties"

step "mirror repository $out"
if [ ! -d "$out/.git" ]; then
  [ ! -e "$out" ] || [ -z "$(ls -A "$out")" ] || die "$out exists and is not a git repository"
  mkdir -p "$out"
  git -C "$out" init --quiet -b main
  created=1
  echo "  created"
fi
out=$(cd "$out" && pwd)
[ -z "$(git -C "$out" status --porcelain)" ] || die "$out has uncommitted changes"
synced=1
while IFS= read -r -d '' f; do
  if [ -f "$out/$f" ] || [ -L "$out/$f" ]; then rm -f "$out/$f"; fi
done < <(git -C "$out" ls-files -z)
git -C "$out" read-tree --empty
find "$out" -mindepth 1 -type d -empty -not -path "$out/.git/*" -delete
cp -R "$tree/." "$out/"
git -C "$out" add -A .

message="Initial commit"
if git -C "$out" rev-parse --quiet --verify HEAD >/dev/null; then
  if git -C "$out" diff --cached --quiet HEAD; then
    synced=""
    echo "  nothing changed since \"$(git -C "$out" log -1 --format=%s)\""
    exit 0
  fi
  message="Update to $version"
  [ "$(git -C "$out" log -1 --format=%s)" != "$message" ] || die "$message is already the last commit, pass --version"
fi

if [ "$skip_build" = 0 ]; then
  step "verification build (everything but running the tests)"
  [ ! -e "$out/local.properties" ] || die "$out/local.properties exists"
  mirror_props="$out/local.properties"
  printf 'sdk.dir=%s\n' "$sdk" > "$mirror_props"
  (cd "$out" && $gradle --quiet build -x test -x testDebugUnitTest -x koverVerify) || die "the mirror does not build"
  rm -f "$mirror_props"
  mirror_props=""
  git -C "$out" clean --quiet -fdX
  echo "  the mirror builds"
fi

step "commit"
GIT_AUTHOR_NAME=$author GIT_AUTHOR_EMAIL=$email GIT_COMMITTER_NAME=$author GIT_COMMITTER_EMAIL=$email \
  git -C "$out" commit --quiet -m "$message"
synced=""
files=$(git -C "$out" ls-files | wc -l | tr -d ' ')
bytes=$(git -C "$out" ls-tree -r -l HEAD | awk '$4 ~ /^[0-9]+$/ { s += $4 } END { print s }')
echo "  $(git -C "$out" log -1 --format='%h %s') ($files files, $((bytes / 1024)) KiB, $(git -C "$out" rev-list --count HEAD) releases)"
