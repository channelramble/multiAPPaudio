#!/bin/sh
# Snapshots this working tree to GitHub as the branch autosync/<branch>, so that work in
# progress is never on one machine only. Meant to be run every 10 minutes by a scheduler (see
# AGENTS.md, "Auto-sync"). It never touches the working tree, the index or the local branch,
# and it never forces a push.
#
# What goes in: every tracked file as it is on disk, and new files of the kinds listed under
# "new files" below (source and text). Anything else that is new waits for a real commit.
#
# What holds it back: a new line that matches a private pattern. The patterns are the built-in
# ones below plus the file named by MAA_AUTOSYNC_PATTERNS (one extended regular expression per
# line, # for comments; default ~/.config/multiappaudio/autosync-patterns). That file holds the
# very things that must not be published, so it must never be in the repository.
#
# Exit status: 0 pushed or nothing to do, 3 held back by a private pattern, 4 the push failed.
set -eu

say() { printf '%s autosync: %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*"; }

root=$(git rev-parse --show-toplevel 2>/dev/null) || { say "not in a git working tree"; exit 1; }
cd "$root"
branch=$(git symbolic-ref --quiet --short HEAD) || { say "no branch checked out, nothing to do"; exit 0; }
case "$branch" in autosync/*) say "on an autosync branch, nothing to do"; exit 0 ;; esac

remote=${MAA_AUTOSYNC_REMOTE:-origin}
ref="refs/heads/autosync/$branch"
tracking="refs/remotes/$remote/autosync/$branch"
gitdir=$(git rev-parse --absolute-git-dir)
lock="$gitdir/autosync.lock"
index="$gitdir/autosync.index"
patterns="$gitdir/autosync.patterns"
errors="$gitdir/autosync.err"

# One run at a time; a lock left by a run that died is taken over after half an hour.
if ! mkdir "$lock" 2>/dev/null; then
    if [ -n "$(find "$lock" -maxdepth 0 -mmin +30 2>/dev/null)" ]; then
        rm -rf "$lock"
        mkdir "$lock"
    else
        say "another run is at work on $branch"
        exit 0
    fi
fi
trap 'rm -rf "$lock" "$index" "$patterns" "$errors"' EXIT INT TERM

# The tree as it is on disk, built in an index of its own.
rm -f "$index"
GIT_INDEX_FILE="$index" git read-tree HEAD
GIT_INDEX_FILE="$index" git add -u >/dev/null 2>&1
# new files: source and text only. A screenshot or a dump left in the tree is not for publishing.
skipped=0
git ls-files --others --exclude-standard > "$errors"
while IFS= read -r f; do
    case "$f" in
        *.kt | *.kts | *.java | *.xml | *.md | *.txt | *.sh | *.yml | *.yaml | *.json | *.toml | *.properties | *.pro | *.gradle | *.cfg | .gitignore | */.gitignore)
            GIT_INDEX_FILE="$index" git add -- "$f" ;;
        *) skipped=$((skipped + 1)) ;;
    esac
done < "$errors"
tree=$(GIT_INDEX_FILE="$index" git write-tree)
head=$(git rev-parse HEAD)

git fetch -q "$remote" "+$ref:$tracking" 2>/dev/null || true
prev=$(git rev-parse -q --verify "$tracking" 2>/dev/null || true)

if [ -n "$prev" ] && [ "$(git rev-parse "$prev^{tree}")" = "$tree" ] && git merge-base --is-ancestor "$head" "$prev"; then
    say "nothing new on $branch"
    exit 0
fi

# What a branch on the remote has already was pushed on purpose and needs no second look; the
# rest is compared against the private patterns, added lines only.
frontier=$(git rev-list --boundary "$head" --not --remotes="$remote" | sed -n 's/^-//p' | head -1)
if [ -z "$frontier" ]; then
    if [ -n "$(git rev-list -n 1 "$head" --not --remotes="$remote")" ]; then
        frontier=$(git hash-object -t tree /dev/null) # nothing of this history is on the remote
    else
        frontier=$head
    fi
fi
{
    printf '%s\n' '([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}' # a hardware (Bluetooth, Wi-Fi) address
    file=${MAA_AUTOSYNC_PATTERNS:-$HOME/.config/multiappaudio/autosync-patterns}
    if [ -f "$file" ]; then grep -v -E '^[[:space:]]*(#|$)' "$file" || true; fi
} > "$patterns"
added() { git diff --unified=0 --no-color "$frontier" "$tree" -- "$@" | grep '^+' | grep -v '^+++' || true; }
hits=$(added . | grep -c -i -E -f "$patterns" || true)
if [ "$hits" -gt 0 ]; then
    say "held back: $hits new line(s) on $branch match a private pattern, in:"
    git diff --name-only "$frontier" "$tree" | while IFS= read -r f; do
        n=$(added "$f" | grep -c -i -E -f "$patterns" || true)
        [ "$n" -gt 0 ] && say "  $f ($n)"
    done
    exit 3
fi

# The snapshot follows the last one, and the branch's own commits stay reachable from it.
parents=""
[ -n "$prev" ] && parents="-p $prev"
if [ -z "$prev" ] || ! git merge-base --is-ancestor "$head" "$prev"; then parents="$parents -p $head"; fi
if [ -z "$prev" ] && [ "$(git rev-parse "$head^{tree}")" = "$tree" ]; then
    commit=$head
else
    # shellcheck disable=SC2086
    commit=$(git commit-tree "$tree" $parents -m "autosync: $branch at $(git rev-parse --short "$head") [skip ci]

Work in progress as it was on disk at $(date -u '+%Y-%m-%d %H:%M UTC'). Not a release; it may not build.")
fi

if git push -q "$remote" "$commit:$ref" 2> "$errors"; then
    git update-ref "$tracking" "$commit"
    note=""
    [ "$skipped" -gt 0 ] && note=", $skipped new file(s) of other kinds left for a real commit"
    say "pushed $branch as autosync/$branch at $(git rev-parse --short "$commit")$note"
else
    say "push failed: $(head -1 "$errors")"
    exit 4
fi
