#!/usr/bin/env bash
# Works out the version of the next release from the existing vX.Y.Z tags.
#
#   push to main            -> highest released version with the patch bumped (first one: 1.0.0)
#   PR titled "<App> vX.Y"  -> X.Y.<next free patch>    ("<App> v.X.Y" and "<App> vX.Y.Z" work too)
#
# A tag that already exists is never reused, so a release can't overwrite another one.
#
# Env in:  EVENT_NAME, APP_NAME, and for pull requests PR_TITLE, PR_ACTION, TITLE_CHANGED
# Out:     key=value lines on stdout and, in GitHub Actions, in $GITHUB_OUTPUT:
#          release (true/false), version, tag, code, prerelease
set -euo pipefail

out() {
  echo "$1=$2"
  if [[ -n "${GITHUB_OUTPUT:-}" ]]; then echo "$1=$2" >> "$GITHUB_OUTPUT"; fi
}

skip() {
  echo "No release: $1" >&2
  out release false
  exit 0
}

tags=$(git tag --list 'v*' | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+$' | sort -V || true)
tag_exists() { grep -qx "v$1" <<< "$tags"; }

case "${EVENT_NAME:?}" in
  push)
    latest=$(tail -n 1 <<< "$tags")
    if [[ -z "$latest" ]]; then
      major=1 minor=0 patch=0
    else
      IFS=. read -r major minor patch <<< "${latest#v}"
      patch=$((patch + 1))
    fi
    prerelease=false
    ;;
  pull_request)
    if [[ "${PR_ACTION:-}" == "edited" && "${TITLE_CHANGED:-false}" != "true" ]]; then
      skip "pull request edited without a title change"
    fi
    shopt -s nocasematch
    pattern="^[[:space:]]*${APP_NAME:?}[[:space:]]+v\.?([0-9]+)\.([0-9]+)(\.([0-9]+))?[[:space:]]*$"
    if [[ ! "${PR_TITLE:-}" =~ $pattern ]]; then
      skip "pull request title '${PR_TITLE:-}' is not '${APP_NAME} vX.Y'"
    fi
    shopt -u nocasematch
    major=$((10#${BASH_REMATCH[1]})) minor=$((10#${BASH_REMATCH[2]}))
    requested_patch=${BASH_REMATCH[4]:-}
    if [[ -n "$requested_patch" ]]; then
      patch=$((10#$requested_patch))
    else
      # Continue after the highest patch already released for X.Y, or start at 0.
      last=$(grep -E "^v${major}\.${minor}\.[0-9]+$" <<< "$tags" | tail -n 1 || true)
      patch=$([[ -n "$last" ]] && echo $(( ${last##*.} + 1 )) || echo 0)
    fi
    prerelease=true
    ;;
  *)
    skip "unsupported event ${EVENT_NAME}"
    ;;
esac

while tag_exists "$major.$minor.$patch"; do patch=$((patch + 1)); done

if (( minor > 99 || patch > 9999 )); then
  echo "Version $major.$minor.$patch does not fit the versionCode scheme (minor <= 99, patch <= 9999)" >&2
  exit 1
fi

version="$major.$minor.$patch"
out release true
out version "$version"
out tag "v$version"
# Android needs a growing integer: X.Y.Z -> X*1000000 + Y*10000 + Z (1.2.3 -> 1020003).
out code $((major * 1000000 + minor * 10000 + patch))
out prerelease "$prerelease"
