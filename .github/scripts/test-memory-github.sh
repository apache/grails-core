#!/bin/bash

#
#  Licensed to the Apache Software Foundation (ASF) under one
#  or more contributor license agreements.  See the NOTICE file
#  distributed with this work for additional information
#  regarding copyright ownership.  The ASF licenses this file
#  to you under the Apache License, Version 2.0 (the
#  "License"); you may not use this file except in compliance
#  with the License.  You may obtain a copy of the License at
#
#    https://www.apache.org/licenses/LICENSE-2.0
#
#  Unless required by applicable law or agreed to in writing,
#  software distributed under the License is distributed on an
#  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
#  KIND, either express or implied.  See the License for the
#  specific language governing permissions and limitations
#  under the License.
#

# The GitHub side of the test memory report (see test-memory-report.sh and the "Test memory report" section of
# AGENTS.md):
#
#   baseline <workflow file> <branch> <dir>
#       Finds the latest run of the workflow on the branch, from a push or a manual run, that has a memory report, and
#       writes the report to <dir>/baseline.json and the run's commit, link and date to <dir>/baseline.env. Exits with
#       3 when no such run is found. EXCLUDE_RUN names a run that is not taken, the run looking for its baseline.
#   comment
#       Writes the memory comment of the open pull request whose head is HEAD_SHA, on branch HEAD_BRANCH of
#       HEAD_REPOSITORY: one section for each workflow of TEST_WORKFLOWS, from its latest run for that commit, compared
#       with its baseline on the base branch of the pull request. The comment is rebuilt as a whole each time, so the
#       workflows can finish in any order; a workflow still running is shown as pending. Nothing is written when the
#       pull request has moved on to another commit, nor when no workflow has a report and no comment exists yet.
#
# Each request goes through gh with GH_TOKEN, against GITHUB_REPOSITORY. A report comes from a workflow run, and the run
# of a pull request runs the code of the pull request, so a report is data that was not checked: it is read from its
# archive only by name, to standard output, within a size limit, and test-memory-report.sh checks every value of it
# before writing one. The pull request, the runs, the commits and the branches are taken from the API, never from a
# report.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=${GITHUB_REPOSITORY:?GITHUB_REPOSITORY is not set}
report_sh="$here/test-memory-report.sh"

MARKER='<!-- grails-test-memory-report -->'
# The workflows that run Test tasks, in the order the comment shows them. Each uploads the report of its run as the
# artifact test-memory-report on a pull request and test-memory-report-<branch> on a branch.
TEST_WORKFLOWS=(.github/workflows/gradle.yml .github/workflows/groovy-joint-workflow.yml)
# A report's archive and the report in it are far smaller than this; anything larger is not read.
MAX_ARCHIVE_BYTES=5000000
MAX_REPORT_BYTES=20000000
# GitHub takes up to 65536 characters in a comment; a byte is never less than a character.
MAX_COMMENT_BYTES=60000
# How many runs named like a baseline are checked before giving up.
MAX_BASELINE_CANDIDATES=5

warn() {
    echo "::warning title=Test memory report::$*"
}

# Reads the report out of the archive of artifact $1 into $2, and checks that it is a JSON object within the limits.
download_report() {
    local id=$1 out=$2 archive
    archive=$(mktemp)
    if ! gh api "repos/$repo/actions/artifacts/$id/zip" > "$archive" \
        || (( $(wc -c < "$archive") > MAX_ARCHIVE_BYTES )); then
        rm -f "$archive"
        return 1
    fi
    # Only the report is taken from the archive, and to standard output, so no path in the archive is ever written.
    unzip -p "$archive" test-memory-report.json 2> /dev/null | head -c $(( MAX_REPORT_BYTES + 1 )) > "$out" || true
    rm -f "$archive"
    (( $(wc -c < "$out") <= MAX_REPORT_BYTES )) && jq -e 'type == "object"' "$out" > /dev/null 2>&1
}

baseline() {
    local workflow=${1:?workflow file} branch=${2:?branch} dir=${3:?directory} candidates id run_id size run
    mkdir -p "$dir"
    [[ "$branch" =~ ^[A-Za-z0-9][A-Za-z0-9_./-]*$ ]] || return 3
    # The artifacts are named after the branch of their run, so one request finds the candidates; whether a candidate
    # really is a run of this workflow on the branch, and not of a pull request whose head branch has the same name,
    # is read from the run itself.
    candidates=$(gh api "repos/$repo/actions/artifacts?name=test-memory-report-$branch&per_page=$MAX_BASELINE_CANDIDATES" \
        --jq '.artifacts[] | select(.expired | not) | [.id, .workflow_run.id, .size_in_bytes] | @tsv') || return 3
    while IFS=$'\t' read -r id run_id size; do
        [[ "$id" =~ ^[0-9]+$ && "$run_id" =~ ^[0-9]+$ && "$size" =~ ^[0-9]+$ ]] || continue
        if [[ "$run_id" == "${EXCLUDE_RUN:-}" ]] || (( size > MAX_ARCHIVE_BYTES )); then continue; fi
        run=$(gh api "repos/$repo/actions/runs/$run_id" --jq \
            '[.event, .head_branch, .path, .head_repository.full_name, .status, .head_sha, .html_url, .created_at] | @tsv') || continue
        local event head_branch path head_repository status sha url date
        IFS=$'\t' read -r event head_branch path head_repository status sha url date <<< "$run"
        [[ ( "$event" == push || "$event" == workflow_dispatch ) && "$head_branch" == "$branch" && "$path" == "$workflow" \
            && "$head_repository" == "$repo" && "$status" == completed ]] || continue
        download_report "$id" "$dir/baseline.json" || continue
        printf 'commit=%s\nurl=%s\ndate=%s\n' "$sha" "$url" "$date" > "$dir/baseline.env"
        return 0
    done <<< "$candidates"
    return 3
}

# The value of $2 in the key=value file $1.
value_of() {
    sed -n "s/^$2=//p" "$1" | head -n 1
}

# Renders the section of one workflow into $1, with the options that follow ($2...).
render_section() {
    local out=$1
    shift
    "$report_sh" render "$@" > "$out"
}

comment() {
    local sha=${HEAD_SHA:-} head_repository=${HEAD_REPOSITORY:-} head_branch=${HEAD_BRANCH:-} work pulls number base labels draft
    # The head repository of a pull request whose fork was deleted is empty: there is nothing to comment on.
    if [[ ! "$sha" =~ ^[0-9a-f]{40}$ || ! "$head_repository" =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ || -z "$head_branch" ]]; then
        echo "No pull request head to comment on: '$sha' of '$head_branch' in '$head_repository'."
        return 0
    fi
    work=$(mktemp -d)
    # shellcheck disable=SC2064
    trap "rm -rf '$work'" RETURN

    # The open pull requests of the head branch whose head is still this commit; once the pull request has moved on,
    # the runs of its new head write the comment.
    pulls=$(gh api -X GET "repos/$repo/pulls" -f state=open -f "head=${head_repository%%/*}:$head_branch" -F per_page=10 \
        --jq ".[] | select(.head.sha == \"$sha\" and .head.repo.full_name == \"$head_repository\")
              | [.number, .base.ref, .draft, ([.labels[].name] | join(\",\"))] | @tsv") || { warn "Could not read the pull requests of $head_branch"; return 0; }
    if [[ -z "$pulls" ]]; then
        echo "No open pull request has $sha as its head."
        return 0
    fi

    # The runs of the commit, newest first: for each workflow, its latest run on a pull request.
    gh api -X GET "repos/$repo/actions/runs" -f "head_sha=$sha" -f event=pull_request -F per_page=100 \
        --jq '.workflow_runs | sort_by(.created_at) | reverse | .[] | [.id, .path, .name, .status, .html_url, .head_sha] | @tsv' \
        > "$work/runs" || { warn "Could not read the runs of $sha"; return 0; }

    while IFS=$'\t' read -r number base draft labels; do
        [[ "$number" =~ ^[0-9]+$ ]] || continue
        if [[ ",$labels," == *",no ci,"* || ( "$draft" == true && ",$labels," != *",run ci,"* ) ]]; then
            echo "Pull request #$number runs no CI."
            continue
        fi
        comment_on "$number" "$base" "$work"
    done <<< "$pulls"
}

comment_on() {
    local number=$1 base=$2 work=$3 workflow run_id path name status url run_sha sections=() any_report=false i
    local dir="$work/pr-$number"
    mkdir -p "$dir"
    i=0
    for workflow in "${TEST_WORKFLOWS[@]}"; do
        i=$(( i + 1 ))
        run_id='' name='' status='' url=''
        while IFS=$'\t' read -r run_id path name status url run_sha; do
            [[ "$path" == "$workflow" && "$run_sha" == "$HEAD_SHA" ]] && break
            run_id=
        done < "$work/runs"
        [[ -n "$run_id" ]] || continue
        local args=(--workflow "$name" --commit "$HEAD_SHA" --run-url "$url" --branch "$base")
        if [[ "$status" != completed ]]; then
            args+=(--pending)
        else
            local artifact
            artifact=$(gh api "repos/$repo/actions/runs/$run_id/artifacts?name=test-memory-report" \
                --jq '.artifacts[] | select(.expired | not) | [.id, .size_in_bytes] | @tsv' | head -n 1) || artifact=
            local artifact_id=${artifact%%$'\t'*} artifact_size=${artifact##*$'\t'}
            if [[ "$artifact_id" =~ ^[0-9]+$ && "$artifact_size" =~ ^[0-9]+$ ]] && (( artifact_size <= MAX_ARCHIVE_BYTES )) \
                && download_report "$artifact_id" "$dir/$i.json"; then
                any_report=true
                if baseline "$workflow" "$base" "$dir/baseline-$i"; then
                    args+=(--baseline "$dir/baseline-$i/baseline.json"
                        --baseline-commit "$(value_of "$dir/baseline-$i/baseline.env" commit)"
                        --baseline-url "$(value_of "$dir/baseline-$i/baseline.env" url)"
                        --baseline-date "$(value_of "$dir/baseline-$i/baseline.env" date)")
                else
                    args+=(--baseline-missing)
                fi
                args+=("$dir/$i.json")
            else
                args+=(--no-data)
            fi
        fi
        printf '%s\0' "${args[@]}" > "$dir/args-$i"
        sections+=("$i")
    done

    local existing
    existing=$(gh api --paginate "repos/$repo/issues/$number/comments" \
        --jq ".[] | select(.user.login == \"github-actions[bot]\" and ((.body // \"\") | startswith(\"$MARKER\"))) | .id" | head -n 1) \
        || { warn "Could not read the comments of #$number"; return 0; }
    if [[ "$any_report" != true && -z "$existing" ]]; then
        echo "No memory report for $HEAD_SHA yet, and pull request #$number has no memory comment to update."
        return 0
    fi

    # The whole comment, each section as detailed as fits: every task, then only the tasks with a notable change,
    # then fewer of them.
    local level body="$dir/body.md"
    for level in full omit 50 20 5; do
        {
            echo "$MARKER"
            echo "## 🧠 Test and compiler memory"
            echo
            echo "The heap of the test JVMs and the compiler daemons of commit \`${HEAD_SHA:0:10}\`, for each workflow compared with its latest run on \`$base\` that has a memory report. This comment is updated as the workflows finish."
            for i in "${sections[@]}"; do
                local section_args=()
                while IFS= read -r -d '' value; do section_args+=("$value"); done < "$dir/args-$i"
                case $level in
                    full) ;;
                    omit) section_args=(--tail omit "${section_args[@]}") ;;
                    *) section_args=(--tail omit --max-rows "$level" "${section_args[@]}") ;;
                esac
                echo
                render_section "$dir/section" "${section_args[@]}" && cat "$dir/section"
            done
            echo
            "$report_sh" legend
        } > "$body"
        (( $(wc -c < "$body") <= MAX_COMMENT_BYTES )) && break
    done
    if (( $(wc -c < "$body") > MAX_COMMENT_BYTES )); then
        head -c $(( MAX_COMMENT_BYTES - 200 )) "$body" | sed '$d' > "$body.cut"
        printf '\n\n… The report is longer than a comment can hold; the step summary of each run has all of it.\n' >> "$body.cut"
        mv "$body.cut" "$body"
    fi

    # The pull request may have moved on while the comment was built.
    local head
    head=$(gh api "repos/$repo/pulls/$number" --jq '.head.sha') || { warn "Could not read pull request #$number"; return 0; }
    if [[ "$head" != "$HEAD_SHA" ]]; then
        echo "Pull request #$number moved on to $head; its runs write the comment."
        return 0
    fi
    if [[ -n "$existing" ]]; then
        echo "Updating comment $existing on pull request #$number"
        jq -n --rawfile body "$body" '{body: $body}' | gh api -X PATCH "repos/$repo/issues/comments/$existing" --input - --silent \
            || warn "Could not update the memory comment of #$number"
    else
        echo "Creating the memory comment on pull request #$number"
        jq -n --rawfile body "$body" '{body: $body}' | gh api -X POST "repos/$repo/issues/$number/comments" --input - --silent \
            || warn "Could not write the memory comment of #$number"
    fi
}

command=${1:-}
shift || true
case $command in
    baseline) baseline "$@" ;;
    comment) comment "$@" ;;
    *) echo "usage: $0 baseline|comment ..." >&2; exit 2 ;;
esac
