#!/usr/bin/env bash
# Publishes HTML test reports to the gh-pages branch (served by GitHub Pages), one folder per
# target, and keeps a comment on each pull request linking to its reports. Run by
# .github/workflows/reports.yml from the default branch; the gh-pages branch is checked out in
# ./site.
#
#   test-reports.sh publish        # after a "Tests" or "Integration tests" run (env below)
#   test-reports.sh prune          # removes the reports of pull requests that have closed
# publish prunes too, so closed pull requests' folders go at the next run as well as daily.
# DRY_RUN=1 skips the push and prints the pull request comment instead of posting it.
#
# Layout of the site:
#   index.html                    main and the open pull requests
#   main/, pr/<number>/           index.html, plus one folder per workflow:
#     unit-tests/ integration/    meta.json and the run's report artifacts
set -euo pipefail

SITE=site
MARKER='<!-- caving-test-reports -->'
: "${REPO:?}" "${GH_TOKEN:?}"
PAGES=$(gh api "repos/$REPO/pages" --jq .html_url 2>/dev/null || echo "https://${REPO%%/*}.github.io/${REPO#*/}/")
PAGES=${PAGES%/}

icon() {
    case "$1" in
        success) echo "✅" ;; failure) echo "❌" ;; cancelled) echo "⏹️" ;; *) echo "⚠️" ;;
    esac
}

# The reports of one target (main or pr/N) as Markdown rows: workflow, result, links.
rows() {
    local target=$1 base=$2 meta
    for meta in "$SITE/$target"/*/meta.json; do
        [ -f "$meta" ] || continue
        local dir links=""
        dir=$(basename "$(dirname "$meta")")
        while IFS=$'\t' read -r name path; do
            links+="${links:+ · }[$name]($base/$target/$dir/$path)"
        done < <(jq -r '.reports[] | [.name, .path] | @tsv' "$meta")
        printf '| %s | %s %s | %s | [run](%s) |\n' "$(jq -r .workflow "$meta")" \
            "$(icon "$(jq -r .conclusion "$meta")")" "$(jq -r .conclusion "$meta")" "${links:-no HTML report}" "$(jq -r .run_url "$meta")"
    done
}

# Very small Markdown table to HTML, for the index pages.
table_html() {
    sed -E 's/\[([^]]+)\]\(([^)]+)\)/<a href="\2">\1<\/a>/g; s/^\| //; s/ \|$//; s/ \| /<\/td><td>/g; s/^/<tr><td>/; s/$/<\/td><\/tr>/'
}

page() {
    local title=$1 body=$2
    cat <<HTML
<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>$title</title>
<style>
  body { font: 15px/1.5 system-ui, sans-serif; max-width: 62rem; margin: 2rem auto; padding: 0 1rem; color: #222; background: #fff; }
  table { border-collapse: collapse; width: 100%; } td, th { text-align: left; padding: .4rem .6rem; border-bottom: 1px solid #ddd; }
  @media (prefers-color-scheme: dark) { body { color: #ddd; background: #161616; } a { color: #8ab4f8; } td, th { border-color: #333; } }
</style></head><body>
$body
</body></html>
HTML
}

write_indexes() {
    local target t body=""
    for target in main $(cd "$SITE" && ls -d pr/* 2>/dev/null | sort -t/ -k2 -n -r); do
        [ -d "$SITE/$target" ] || continue
        local label=$target up=..
        [ "$target" = main ] || { label="Pull request #${target#pr/}"; up=../..; }
        page "Test reports: $label" "<p><a href=\"$up/index.html\">All test reports</a></p>
<h1>$label</h1>
<table><tr><th>Workflow</th><th>Result</th><th>Reports</th><th>Run</th></tr>
$(rows "$target" "$up" | table_html)
</table>" > "$SITE/$target/index.html"
        t=$(rows "$target" . | table_html)
        body+="<h2><a href=\"$target/\">$label</a></h2><table><tr><th>Workflow</th><th>Result</th><th>Reports</th><th>Run</th></tr>$t</table>"
    done
    page "Caving app test reports" "<h1>Caving app test reports</h1>
<p>HTML reports from the latest runs on <code>main</code> and on each open pull request.
The manager's Rust tests have no HTML report; see their runs on <a href=\"https://github.com/$REPO/actions\">GitHub Actions</a>.</p>
$body" > "$SITE/index.html"
    touch "$SITE/.nojekyll"
}

push_site() {
    local message=$1
    if [ -n "${DRY_RUN:-}" ]; then echo "(dry run) would commit and push: $message"; return 0; fi
    git -C "$SITE" config user.name "github-actions[bot]"
    git -C "$SITE" config user.email "41898282+github-actions[bot]@users.noreply.github.com"
    git -C "$SITE" add -A
    git -C "$SITE" diff --cached --quiet && return 0
    git -C "$SITE" commit -q -m "$message"
    for _ in 1 2 3; do
        git -C "$SITE" push -q origin HEAD:gh-pages && return 0
        git -C "$SITE" pull -q --rebase origin gh-pages
    done
    return 1
}

comment() {
    local pr=$1 body id
    body="$MARKER
### Test reports
| Workflow | Result | Reports | Run |
|---|---|---|---|
$(rows "pr/$pr" "$PAGES")

All reports: $PAGES/pr/$pr/ · updated for ${HEAD_SHA:0:7}"
    if [ -n "${DRY_RUN:-}" ]; then printf '(dry run) comment on #%s:\n%s\n' "$pr" "$body"; return 0; fi
    id=$(gh api "repos/$REPO/issues/$pr/comments" --paginate --jq ".[] | select(.body | startswith(\"$MARKER\")) | .id" | head -1)
    if [ -n "$id" ]; then
        gh api -X PATCH "repos/$REPO/issues/comments/$id" -f body="$body" >/dev/null
    else
        gh api -X POST "repos/$REPO/issues/$pr/comments" -f body="$body" >/dev/null
    fi
}

publish() {
    : "${RUN_ID:?}" "${RUN_EVENT:?}" "${HEAD_BRANCH:?}" "${HEAD_SHA:?}" "${HEAD_REPO:?}" "${WORKFLOW:?}" "${CONCLUSION:?}" "${RUN_URL:?}"
    local target pr="" slug
    if [ "$RUN_EVENT" = pull_request ]; then
        # A fork's HTML would run on this site, so only this repository's pull requests are published.
        if [ "$HEAD_REPO" != "$REPO" ]; then echo "Pull request from a fork: reports not published."; return 0; fi
        pr=$(gh pr list -R "$REPO" --head "$HEAD_BRANCH" --state open --json number --jq '.[0].number // empty')
        if [ -z "$pr" ]; then echo "No open pull request for $HEAD_BRANCH."; return 0; fi
        target=pr/$pr
    elif [ "$RUN_EVENT" = push ] && [ "$HEAD_BRANCH" = main ]; then
        target=main
    else
        echo "Not a pull request or a push to main: nothing to publish."; return 0
    fi
    case "$WORKFLOW" in
        Tests) slug=unit-tests ;; "Integration tests") slug=integration ;; *) slug=$(echo "$WORKFLOW" | tr 'A-Z ' 'a-z-') ;;
    esac

    local dest=$SITE/$target/$slug tmp
    tmp=$(mktemp -d)
    gh run download "$RUN_ID" -R "$REPO" -D "$tmp" || true
    rm -rf "$dest" && mkdir -p "$dest"
    local reports="[]" dir name index
    for dir in "$tmp"/*/; do
        [ -d "$dir" ] || continue
        name=$(basename "$dir")
        index=$(cd "$dir" && find . -path '*androidTests/connected/debug/index.html' -o -path './index.html' | head -1)
        [ -n "$index" ] || continue
        cp -r "$dir" "$dest/$name"
        reports=$(jq -c --arg n "$name" --arg p "$name/${index#./}" '. + [{name: $n, path: $p}]' <<<"$reports")
    done
    jq -n --arg w "$WORKFLOW" --arg c "$CONCLUSION" --arg s "$HEAD_SHA" --arg u "$RUN_URL" --argjson r "$reports" \
        '{workflow: $w, conclusion: $c, sha: $s, run_url: $u, reports: $r}' > "$dest/meta.json"
    remove_closed
    write_indexes
    push_site "Reports: $target $slug (${HEAD_SHA:0:7})"
    [ -z "$pr" ] || comment "$pr"
    echo "Published to $PAGES/$target/"
}

# Deletes the folders of pull requests that are no longer open.
remove_closed() {
    local dir pr state
    for dir in "$SITE"/pr/*/; do
        [ -d "$dir" ] || continue
        pr=$(basename "$dir")
        state=$(gh pr view "$pr" -R "$REPO" --json state --jq .state 2>/dev/null || echo UNKNOWN)
        if [ "$state" = CLOSED ] || [ "$state" = MERGED ]; then
            echo "Removing the reports of #$pr ($state)"
            rm -rf "$dir"
        fi
    done
}

prune() {
    remove_closed
    write_indexes
    push_site "Reports: remove closed pull requests"
}

"$@"
