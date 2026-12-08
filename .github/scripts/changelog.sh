#!/usr/bin/env bash
# Writes release notes in Markdown, built from the commit messages since the previous release tag.
# Conventional Commit prefixes (feat:, fix:, perf:, ...) sort entries into sections; anything
# else lands under "Other changes".
#
# Usage: changelog.sh <new-tag> [<owner/repo>]    (prints to stdout)
set -euo pipefail

new_tag=${1:?new tag}
repo=${2:-}

# The newest earlier release this commit builds on. Tags on HEAD itself (a re-run, or a
# pull-request release of the same commit) are skipped so the range is never empty by accident.
start=HEAD
if [[ -n "$(git tag --points-at HEAD --list 'v*')" ]]; then start=HEAD^; fi
previous=$(git describe --tags --abbrev=0 --match 'v[0-9]*.[0-9]*.[0-9]*' "$start" 2>/dev/null || true)
range=${previous:+$previous..}HEAD

declare -A titles=(
  [feat]="Features"
  [fix]="Bug fixes"
  [perf]="Performance"
  [refactor]="Refactoring"
  [docs]="Documentation"
  [test]="Tests"
  [build]="Build and dependencies"
  [ci]="CI"
  [chore]="Maintenance"
  [other]="Other changes"
)
order=(feat fix perf refactor docs test build ci chore other)
declare -A sections=()

while IFS=$'\t' read -r hash subject; do
  [[ -z "$hash" ]] && continue
  type=other
  text=$subject
  # "type(scope)!: description" -> section "type", entry "**scope:** description"
  if [[ "$subject" =~ ^([a-zA-Z]+)(\(([^\)]*)\))?(!)?:[[:space:]]*(.+)$ ]]; then
    candidate=${BASH_REMATCH[1],,}
    if [[ -n "${titles[$candidate]:-}" && "$candidate" != other ]]; then
      type=$candidate
      text=${BASH_REMATCH[5]}
      [[ -n "${BASH_REMATCH[3]}" ]] && text="**${BASH_REMATCH[3]}:** $text"
      [[ -n "${BASH_REMATCH[4]}" ]] && text="**Breaking:** $text"
    fi
  fi
  sections[$type]+="- ${text} (${hash})"$'\n'
done < <(git log --no-merges --pretty=format:'%h%x09%s' "$range"; echo)

echo "## What's changed"
echo
if (( ${#sections[@]} == 0 )); then
  echo "No new commits since ${previous}."
  echo
fi
for type in "${order[@]}"; do
  [[ -z "${sections[$type]:-}" ]] && continue
  echo "### ${titles[$type]}"
  echo
  printf '%s\n' "${sections[$type]}"
done

if [[ -n "$repo" && -n "$previous" ]]; then
  echo "**Full changelog:** https://github.com/${repo}/compare/${previous}...${new_tag}"
elif [[ -n "$repo" ]]; then
  echo "**Full changelog:** https://github.com/${repo}/commits/${new_tag}"
fi
