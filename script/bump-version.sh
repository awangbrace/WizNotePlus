#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VERSION_FILE="$ROOT_DIR/VERSION"
SEMVER_RE='^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$'

if [ $# -ne 1 ]; then
  echo "Usage: $0 <major|minor|patch|X.Y.Z|X.Y.Z-pre>" >&2
  exit 1
fi

if [ ! -f "$VERSION_FILE" ]; then
  echo "Missing VERSION file: $VERSION_FILE" >&2
  exit 1
fi

current="$(tr -d '[:space:]' < "$VERSION_FILE")"
numeric="$(printf '%s' "$current" | sed -E 's/^([0-9]+\.[0-9]+\.[0-9]+).*/\1/')"
IFS='.' read -r major minor patch <<< "$numeric"

arg="${1#v}"
case "$arg" in
  major) next="$((major + 1)).0.0" ;;
  minor) next="${major}.$((minor + 1)).0" ;;
  patch) next="${major}.${minor}.$((patch + 1))" ;;
  *)     next="$arg" ;;
esac

if ! [[ "$next" =~ $SEMVER_RE ]]; then
  echo "Invalid SemVer version: '$next' (expected X.Y.Z or X.Y.Z-prerelease)" >&2
  exit 1
fi

printf '%s\n' "$next" > "$VERSION_FILE"
echo "Updated VERSION: $current -> $next"
echo
echo "Next steps:"
echo "  1. Update CHANGELOG.md with a '## [$next] - $(date +%Y-%m-%d)' section."
echo "  2. Commit and tag:"
echo "     git add VERSION CHANGELOG.md"
echo "     git commit -m \"chore(release): v$next\""
echo "     git tag -a \"v$next\" -m \"Release v$next\""
echo "     git push origin main \"v$next\""
