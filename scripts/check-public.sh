#!/bin/bash
# The public-repository gate: fails when a tracked file or a commit message carries something that must not
# be published. Run it before every commit (also `make -C mac check`).
#
# Checks tracked files for home-folder paths, email addresses, a signing team or identity, IPv4 addresses
# outside the documentation ranges, key-shaped strings, and the words listed one per line in the untracked
# scripts/.denylist (device names, real names); and commit messages for attribution lines.
set -uo pipefail

cd "$(git rev-parse --show-toplevel)"
failed=0

report() {
  echo "check-public: $1" >&2
  failed=1
}

# Text files git tracks, without this script (it names the patterns it looks for).
files() { git ls-files -z | grep -zv '^scripts/check-public.sh$'; }

search() {
  files | xargs -0 grep -nIE "$1" 2>/dev/null
}

if matches=$(search '/(Users|home)/[A-Za-z0-9._-]+' | grep -vE '/Users/Shared'); then
  report "home folder paths:"; echo "$matches" >&2
fi

# Each address on its own (file:line:address), so a line's other text can't hide one. Fine: the reserved
# example domains, GitHub noreply addresses, @2x image names and Kotlin's labelled this (this@KeyboardView.x).
if matches=$(files | xargs -0 grep -noIE '[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}' 2>/dev/null \
  | grep -vE '@(example\.(com|org|net)|github\.com)\b|@([A-Za-z0-9-]+\.)*example$|@[0-9]x\.png|noreply@|:this@[A-Z]'); then
  report "email addresses:"; echo "$matches" >&2
fi

if matches=$(search 'DEVELOPMENT_TEAM *= *[A-Z0-9]{10}' | grep -vE '^mac/Config/Local\.xcconfig\.example:.*// *DEVELOPMENT_TEAM = ABCDE12345'); then
  report "a signing team:"; echo "$matches" >&2
fi

if matches=$(search 'Developer ID Application: *[A-Za-z]'); then
  report "a signing identity with a name:"; echo "$matches" >&2
fi

if matches=$(search '\b([0-9]{1,3}\.){3}[0-9]{1,3}\b' \
  | grep -vE '\b(192\.0\.2|198\.51\.100|203\.0\.113)\.[0-9]{1,3}\b|\b169\.254\.[0-9]{1,3}\.[0-9]{1,3}\b|\b127\.0\.0\.1\b|\b0\.0\.0\.0\b'); then
  report "IPv4 addresses outside the documentation ranges (192.0.2.0/24, 198.51.100.0/24, 203.0.113.0/24; link-local and loopback are fine):"; echo "$matches" >&2
fi

key_patterns='sk-(ant|proj|or)-[A-Za-z0-9_-]{20,}|gh[pousr]_[A-Za-z0-9]{30,}|AKIA[0-9A-Z]{16}|xox[baprs]-[A-Za-z0-9-]{10,}|-----BEGIN [A-Z ]*PRIVATE KEY-----|AIza[0-9A-Za-z_-]{35}'
if matches=$(search "$key_patterns"); then
  report "key-shaped strings (make test keys at run time instead):"; echo "$matches" >&2
fi

if [ -f scripts/.denylist ]; then
  while IFS= read -r word; do
    [ -z "$word" ] && continue
    case "$word" in \#*) continue ;; esac
    if matches=$(files | xargs -0 grep -nIiF -- "$word" 2>/dev/null); then
      report "a denylisted word:"; echo "$matches" | sed "s/$word/<denylisted>/Ig" >&2
    fi
    if git log --format=%B | grep -qiF -- "$word"; then
      report "a denylisted word in a commit message"
    fi
  done < scripts/.denylist
fi

if git log --format=%B | grep -qiE '^(Co-Authored-By|Generated with)'; then
  report "attribution lines in commit messages"
fi

if [ "$failed" -ne 0 ]; then
  echo "check-public: failed" >&2
  exit 1
fi
echo "check-public: ok"
