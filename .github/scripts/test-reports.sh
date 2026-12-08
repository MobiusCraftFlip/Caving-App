#!/usr/bin/env bash
# Publishes HTML test reports to an S3 bucket served as a website (Garage's web endpoint, at
# REPORTS_URL), and keeps a comment on each pull request linking to its reports. Run by
# .github/workflows/reports.yml from the default branch, after every run of "Tests" or
# "Integration tests", whether it passed, failed or was cancelled.
#
#   test-reports.sh publish        # after a run (env below)
#   test-reports.sh indexes        # rebuilds the index pages only
# DRY_RUN=1 skips the upload and prints the pull request comment instead of posting it.
#
# The bucket is only ever added to: each run gets a new folder, and nothing is deleted or
# overwritten except the index pages. Only the runs' meta.json files are downloaded (to build
# the indexes), so the bucket can grow without slowing this down.
#
# Layout:
#   index.html                          main's latest runs, and every pull request
#   main/index.html, pr/<n>/index.html  every run of main or of that pull request, newest first
#   main/<run>-<attempt>-<workflow>/    meta.json and that run's report artifacts
#   pr/<n>/<run>-<attempt>-<workflow>/
set -euo pipefail

SITE=site
MARKER='<!-- caving-test-reports -->'
: "${REPO:?}" "${GH_TOKEN:?}"
BUCKET=${REPORTS_BUCKET:-caving-reports}
PAGES=${REPORTS_URL:-https://caving-reports.k3s.scoutdev.org}
PAGES=${PAGES%/}
s3() { aws s3 --endpoint-url "${S3_ENDPOINT:?}" --only-show-errors "$@"; }

icon() {
    case "$1" in
        success) echo "✅" ;; failure) echo "❌" ;; cancelled) echo "⏹️" ;; *) echo "⚠️" ;;
    esac
}

# The runs of one target (main or pr/N), newest first, as "created<TAB>meta.json path".
runs() {
    local meta
    for meta in "$SITE/$1"/*/meta.json; do
        [ -f "$meta" ] || continue
        printf '%s\t%s\n' "$(jq -r '.created // ""' "$meta")" "$meta"
    done | LC_ALL=C sort -r   # byte order: undated (older) runs last
}

# The newest run of each workflow of a target.
latest() {
    # cut, not read: read drops the empty first field of a run with no date (published before
    # runs had one).
    runs "$1" | cut -f2 | while read -r meta; do
        printf '%s\t%s\n' "$(jq -r .workflow "$meta")" "$meta"
    done | awk -F'\t' '!seen[$1]++ { print $2 }'
}

# Markdown rows (when, workflow, result, reports, run) for the given meta.json files, with
# links relative to base.
rows() {
    local base=$1 meta
    while read -r meta; do
        [ -n "$meta" ] || continue
        local dir links="" target
        dir=$(dirname "${meta#"$SITE"/}")
        while IFS=$'\t' read -r name path; do
            links+="${links:+ · }[$name]($base/$dir/$path)"
        done < <(jq -r '.reports[] | [.name, .path] | @tsv' "$meta")
        printf '| %s | %s | %s %s | %s | [run](%s) |\n' "$(jq -r '(.created // "") | .[0:16] | sub("T"; " ")' "$meta")" \
            "$(jq -r .workflow "$meta")" "$(icon "$(jq -r .conclusion "$meta")")" "$(jq -r .conclusion "$meta")" \
            "${links:-no HTML report}" "$(jq -r .run_url "$meta")"
    done
}

# Very small Markdown table to HTML, for the index pages.
table_html() {
    echo "<table><tr><th>When (UTC)</th><th>Workflow</th><th>Result</th><th>Reports</th><th>Run</th></tr>"
    sed -E 's/\[([^]]+)\]\(([^)]+)\)/<a href="\2">\1<\/a>/g; s/^\| //; s/ \|$//; s/ \| /<\/td><td>/g; s/^/<tr><td>/; s/$/<\/td><\/tr>/'
    echo "</table>"
}

page() {
    local title=$1 body=$2
    cat <<HTML
<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>$title</title>
<style>
  body { font: 15px/1.5 system-ui, sans-serif; max-width: 70rem; margin: 2rem auto; padding: 0 1rem; color: #222; background: #fff; }
  table { border-collapse: collapse; width: 100%; } td, th { text-align: left; padding: .4rem .6rem; border-bottom: 1px solid #ddd; }
  .state { font-size: .8em; opacity: .7; font-weight: normal; }
  @media (prefers-color-scheme: dark) { body { color: #ddd; background: #161616; } a { color: #8ab4f8; } td, th { border-color: #333; } }
</style></head><body>
$body
</body></html>
HTML
}

write_indexes() {
    local target body="" states
    # Pull request states, to label them (their reports stay either way).
    states=$(gh pr list -R "$REPO" --state all --limit 1000 --json number,state --jq '.[] | "\(.number)\t\(.state)"' 2>/dev/null || true)
    for target in main $(cd "$SITE" && ls -d pr/* 2>/dev/null | sort -t/ -k2 -n -r); do
        [ -d "$SITE/$target" ] || continue
        local label=$target up=.. state=""
        if [ "$target" != main ]; then
            label="Pull request #${target#pr/}"; up=../..
            state=$(awk -F'\t' -v n="${target#pr/}" '$1 == n { print tolower($2) }' <<<"$states")
        fi
        page "Test reports: $label" "<p><a href=\"$up/index.html\">All test reports</a></p>
<h1>$label <span class=\"state\">$state</span></h1>
<h2>Latest</h2>
$(latest "$target" | rows "$up" | table_html)
<h2>Every run</h2>
$(runs "$target" | cut -f2 | rows "$up" | table_html)" > "$SITE/$target/index.html"
        body+="<h2><a href=\"$target/\">$label</a> <span class=\"state\">$state</span></h2>$(latest "$target" | rows . | table_html)"
    done
    page "Caving app test reports" "<h1>Caving app test reports</h1>
<p>HTML reports from every run on <code>main</code> and on each pull request, passed or failed; below
are the latest of each. The manager's Rust tests have no HTML report; see their runs on
<a href=\"https://github.com/$REPO/actions\">GitHub Actions</a>.</p>
$body" > "$SITE/index.html"
}

# Downloads the meta.json files only: enough to build the indexes.
fetch_metas() {
    mkdir -p "$SITE"
    s3 sync "s3://$BUCKET" "$SITE" --exclude '*' --include '*/meta.json'
}

# Uploads what's new. No --delete: nothing already in the bucket is removed.
upload() {
    local message=$1
    if [ -n "${DRY_RUN:-}" ]; then echo "(dry run) would upload: $message"; return 0; fi
    # no-cache: browsers check back, so the index pages show new runs straight away.
    s3 sync "$SITE" "s3://$BUCKET" --cache-control no-cache
    echo "Uploaded: $message"
}

comment() {
    local pr=$1 body id
    body="$MARKER
### Test reports
| When (UTC) | Workflow | Result | Reports | Run |
|---|---|---|---|---|
$(latest "pr/$pr" | rows "$PAGES")

Every run of this pull request: $PAGES/pr/$pr/ · updated for ${HEAD_SHA:0:7}"
    if [ -n "${DRY_RUN:-}" ]; then printf '(dry run) comment on #%s:\n%s\n' "$pr" "$body"; return 0; fi
    id=$(gh api "repos/$REPO/issues/$pr/comments" --paginate --jq ".[] | select(.body | startswith(\"$MARKER\")) | .id" | head -1)
    if [ -n "$id" ]; then
        gh api -X PATCH "repos/$REPO/issues/comments/$id" -f body="$body" >/dev/null
    else
        gh api -X POST "repos/$REPO/issues/$pr/comments" -f body="$body" >/dev/null
    fi
}

publish() {
    : "${RUN_ID:?}" "${RUN_EVENT:?}" "${HEAD_BRANCH:?}" "${HEAD_SHA:?}" "${HEAD_REPO:?}" "${WORKFLOW:?}" "${RUN_URL:?}"
    local conclusion=${CONCLUSION:-unknown} attempt=${RUN_ATTEMPT:-1} target pr="" slug
    if [ "$RUN_EVENT" = pull_request ]; then
        # A fork's HTML would run on this site, so only this repository's pull requests are published.
        if [ "$HEAD_REPO" != "$REPO" ]; then echo "Pull request from a fork: reports not published."; return 0; fi
        pr=$(gh pr list -R "$REPO" --head "$HEAD_BRANCH" --state all --json number,headRefOid \
            --jq "map(select(.headRefOid == \"$HEAD_SHA\")) + . | .[0].number // empty")
        if [ -z "$pr" ]; then echo "No pull request for $HEAD_BRANCH."; return 0; fi
        target=pr/$pr
    elif [ "$RUN_EVENT" = push ] && [ "$HEAD_BRANCH" = main ]; then
        target=main
    else
        echo "Not a pull request or a push to main: nothing to publish."; return 0
    fi
    case "$WORKFLOW" in
        Tests) slug=unit-tests ;; "Integration tests") slug=integration ;; *) slug=$(echo "$WORKFLOW" | tr 'A-Z ' 'a-z-') ;;
    esac

    fetch_metas
    local dest=$SITE/$target/$RUN_ID-$attempt-$slug tmp
    if [ -f "$dest/meta.json" ]; then echo "Already published: $target/${dest##*/}"; return 0; fi
    tmp=$(mktemp -d)
    # Failed runs upload their reports too; a run that stopped before writing any (e.g. a build
    # error) is still listed, with a link to it.
    gh run download "$RUN_ID" -R "$REPO" -D "$tmp" || echo "No artifacts for run $RUN_ID."
    mkdir -p "$dest"
    local reports="[]" dir name index
    for dir in "$tmp"/*/; do
        [ -d "$dir" ] || continue
        name=$(basename "$dir")
        index=$(cd "$dir" && find . -path '*androidTests/connected/debug/index.html' -o -path './index.html' | head -1)
        [ -n "$index" ] || continue
        cp -r "$dir" "$dest/$name"
        reports=$(jq -c --arg n "$name" --arg p "$name/${index#./}" '. + [{name: $n, path: $p}]' <<<"$reports")
    done
    jq -n --arg w "$WORKFLOW" --arg c "$conclusion" --arg s "$HEAD_SHA" --arg u "$RUN_URL" --argjson r "$reports" \
        --arg id "$RUN_ID" --arg a "$attempt" --arg t "$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
        '{workflow: $w, conclusion: $c, sha: $s, run_url: $u, run_id: $id, attempt: $a, created: $t, reports: $r}' > "$dest/meta.json"
    write_indexes
    upload "Reports: $target ${dest##*/} ($conclusion, ${HEAD_SHA:0:7})"
    [ -z "$pr" ] || comment "$pr"
    echo "Published to $PAGES/$target/${dest##*/}/"
}

indexes() {
    fetch_metas
    write_indexes
    upload "Reports: index pages"
}

"$@"
