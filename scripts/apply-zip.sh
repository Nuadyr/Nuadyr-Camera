#!/usr/bin/env bash
# Applies a zip to this repository: every file in the zip is copied over the repo at the same path,
# and every path listed in DELETE.txt inside the zip is removed. The zip root is the repo root.
#
# Usage: bash scripts/apply-zip.sh <zip> [strip]
#   strip=1  the zip holds one wrapper folder; drop it first.
# Environment:
#   INCLUDE_WORKFLOWS=true  also apply / delete files under .github/workflows (needs a token that may push them).
#
# Stages the result with `git add -A`; committing is left to the caller.
set -euo pipefail

ZIP="${1:?usage: apply-zip.sh <zip> [strip]}"
STRIP="${2:-0}"
INCLUDE_WORKFLOWS="${INCLUDE_WORKFLOWS:-false}"
WORKFLOWS_DIR=".github/workflows"
DELETE_LIST="DELETE.txt"
EXECUTABLE_FILES=(gradlew scripts/*.sh)

fail() { echo "::error::$*" >&2; exit 1; }
note() { echo "$*" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"; }

[ -f "$ZIP" ] || fail "Zip not found: $ZIP"

# A safe repo-relative path: no absolute path, no .. segment, nothing inside .git.
is_safe_path() {
  local p="$1"
  [[ -n "$p" && "$p" != /* && "$p" != ".git" && "$p" != .git/* ]] || return 1
  [[ "$p" != ".." && "$p" != ../* && "$p" != */../* && "$p" != */.. ]] || return 1
}

is_workflow_path() { [[ "$1" == "$WORKFLOWS_DIR" || "$1" == "$WORKFLOWS_DIR"/* ]]; }

while IFS= read -r entry; do
  is_safe_path "$entry" || fail "Unsafe path in zip: $entry"
done < <(unzip -Z1 "$ZIP")

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
unzip -q "$ZIP" -d "$WORK"
rm -rf "$WORK/__MACOSX"

if [ "$STRIP" = "1" ]; then
  mapfile -t tops < <(find "$WORK" -mindepth 1 -maxdepth 1)
  [ "${#tops[@]}" -eq 1 ] && [ -d "${tops[0]}" ] || fail "strip=1 needs exactly one top-level folder in the zip."
  STAGE="${tops[0]}"
else
  STAGE="$WORK"
fi

skipped=0
if [ "$INCLUDE_WORKFLOWS" != "true" ] && [ -d "$STAGE/$WORKFLOWS_DIR" ]; then
  skipped="$(find "$STAGE/$WORKFLOWS_DIR" -type f | wc -l)"
  rm -rf "$STAGE/$WORKFLOWS_DIR"
fi

deleted=0
if [ -f "$STAGE/$DELETE_LIST" ]; then
  while IFS= read -r line || [ -n "$line" ]; do
    path="$(printf '%s' "$line" | sed -e 's/\r$//' -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' -e 's#^\./##')"
    [[ -z "$path" || "$path" == \#* ]] && continue
    is_safe_path "$path" || fail "Unsafe path in $DELETE_LIST: $path"
    if is_workflow_path "$path" && [ "$INCLUDE_WORKFLOWS" != "true" ]; then
      note "- Not deleted (workflows need WORKFLOW_PAT): \`$path\`"
      continue
    fi
    if [ -e "$path" ]; then
      rm -rf -- "$path"
      deleted=$((deleted + 1))
    else
      note "- Already gone: \`$path\`"
    fi
  done < "$STAGE/$DELETE_LIST"
  rm -f "$STAGE/$DELETE_LIST"
fi

added="$(find "$STAGE" -type f | wc -l)"
cp -a "$STAGE"/. .

# Browser uploads and Windows zips lose the executable bit.
for f in "${EXECUTABLE_FILES[@]}"; do
  [ -f "$f" ] && chmod +x "$f"
done

git add -A

note "### Applied \`$ZIP\`"
note "- Files written: $added"
note "- Paths deleted: $deleted"
[ "$skipped" -gt 0 ] && note "- Workflow files skipped: $skipped (add a WORKFLOW_PAT secret to apply them)"
exit 0
