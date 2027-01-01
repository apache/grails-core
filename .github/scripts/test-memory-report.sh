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

# The test memory report: reads the garbage collection logs the test JVMs of a Gradle build write when the build runs
# with -PtestMemoryReport or GRAILS_TEST_MEMORY_REPORT=true (see gradle/test-memory.settings.gradle), and renders them,
# compared with an earlier run, as Markdown. See the "Test memory report" section of AGENTS.md.
#
#   collect <job> <out.json> [<dir>...]  Reads build/test-memory/<task>/ of every Test task under the directories
#                                        (default: .) into one report of the job <job>.
#   merge <out.json> <job.json>...       Merges the reports of the jobs of a workflow run into one report of the run.
#   render [options] <report.json>       Writes the Markdown of a report of a job or of a run, compared with a
#                                        baseline report if one is given:
#       --baseline <report.json>         the report of the run to compare with
#       --workflow <name>                the workflow the report is of, the heading of the section
#       --commit <sha>  --run-url <url>  the commit and the run the report is of
#       --branch <name>                  the branch the baseline was looked for on
#       --baseline-commit <sha>  --baseline-url <url>  --baseline-date <date>  the run the baseline is of
#       --baseline-missing               the branch has no run with a report, so nothing is compared
#       --pending | --no-data            the workflow has not finished, or finished without a report
#       --tail omit                      leaves out the tasks without a notable change, which are otherwise listed in a
#                                        collapsed block for each job
#       --max-rows <n>                   lists at most n tasks with a notable change
#   legend                               Writes how to read the report.
#
# Every value taken from a report is checked before it is written: a report can come from a pull request, whose code
# wrote it. Names have to match a strict pattern and numbers have to be numbers in range, or the record is left out.
# Memory is kept in KiB and written in MiB. Needs bash and jq 1.6 or later.
set -euo pipefail

# A change of the heap left after collections, or of the footprint, counts as notable when it is at least this many
# percent and KiB: the heap left after collections of the same code differs by a few MiB between runs.
NOTABLE_PERCENT=10
NOTABLE_KIB=$(( 32 * 1024 ))
# A task is near its limit when the heap left after a collection reached this many percent of its maximum heap.
NEAR_LIMIT_PERCENT=90

# One test JVM's garbage collection log, as written with -Xlog:gc,gc+init,gc+metaspace,gc+exit*, read into its peaks.
# A pause line gives the heap used before and after it and the heap committed, in whole MiB; the init lines give the
# maximum heap; the metaspace lines its use and commitment; and the heap summary the JVM writes when it exits gives the
# heap and metaspace at exit, and shows that the JVM ended normally. G1, Parallel and Serial write these lines; another
# collector leaves the peaks empty.
read -r -d '' WORKER_JQ << 'EOF' || true
def kib($n; $u): ($n | tonumber) * ({"K": 1, "M": 1024, "G": 1048576}[$u]);
def first_match($re): [capture($re)][0];
def top($a; $b): if $a == null then $b elif $b == null then $a elif $a > $b then $a else $b end;
reduce (inputs | first_match("^\\[[^\\]]*\\]\\[[^\\]]*\\]\\[(?<tags>[^\\]]*)\\] (?<msg>.*)$") // empty
        | .tags |= gsub(" "; "")) as $l (
  {heapMax: null, peakUsed: null, peakAfterGc: null, peakCommitted: null, metaspaceCommitted: null,
   fullPauses: 0, exited: false, exitUsed: 0, exitCommitted: 0};
  if $l.tags == "gc" then
    ($l.msg | first_match("^GC\\(\\d+\\) (?<kind>Pause .*?) (?<b>\\d+)(?<bu>[KMG])->(?<a>\\d+)(?<au>[KMG])\\((?<c>\\d+)(?<cu>[KMG])\\)")) as $p
    | if $p then
        .peakUsed = top(.peakUsed; kib($p.b; $p.bu))
        | .peakCommitted = top(.peakCommitted; kib($p.c; $p.cu))
        # Remark and Cleanup collect nothing, so only what a young or full collection leaves counts.
        | if ($p.kind | test("^Pause (Young|Full)")) then .peakAfterGc = top(.peakAfterGc; kib($p.a; $p.au)) else . end
        # A full collection the heap needed, not one a test asked for with System.gc().
        | if ($p.kind | startswith("Pause Full")) and ($p.kind | contains("System.gc()") | not) then .fullPauses += 1 else . end
      else . end
  elif $l.tags == "gc,init" then
    ($l.msg | first_match("^(Heap )?Max Capacity: (?<n>\\d+)(?<u>[KMG])")) as $m
    | if $m then .heapMax = kib($m.n; $m.u) else . end
  elif $l.tags == "gc,metaspace" then
    ($l.msg | first_match("^GC\\(\\d+\\) Metaspace: \\d+[KMG]\\((?<b>\\d+)(?<bu>[KMG])\\)->\\d+[KMG]\\((?<a>\\d+)(?<au>[KMG])\\)")) as $m
    | if $m then .metaspaceCommitted = top(.metaspaceCommitted; top(kib($m.b; $m.bu); kib($m.a; $m.au))) else . end
  elif $l.tags == "gc,heap,exit" or $l.tags == "gc,exit" then
    ($l.msg | first_match("^ (?<name>\\S.*?)\\s+total (reserved \\d+K, committed )?(?<c>\\d+)K, used (?<u>\\d+)K")) as $h
    | ($l.msg | first_match("^ Metaspace\\s+used \\d+K, committed (?<c>\\d+)K")) as $m
    | if $l.msg == "Heap" then .exited = true
      elif $m then .metaspaceCommitted = top(.metaspaceCommitted; $m.c | tonumber)
      elif $h then .exitUsed += ($h.u | tonumber) | .exitCommitted += ($h.c | tonumber)
      else . end
  else . end
)
| if .exited then .peakUsed = top(.peakUsed; .exitUsed) | .peakCommitted = top(.peakCommitted; .exitCommitted) else . end
| .footprint = (if .peakCommitted == null then null else .peakCommitted + (.metaspaceCommitted // 0) end)
| del(.exitUsed, .exitCommitted)
EOF

# A Test task: its task.json and the peaks of its JVMs ($workers), the highest of each over the JVMs.
read -r -d '' TASK_JQ << 'EOF' || true
def top($a; $b): if $a == null then $b elif $b == null then $a elif $a > $b then $a else $b end;
def highest(f): reduce ($workers[] | f) as $x (null; top(.; $x));
{
  build: .build,
  task: .task,
  workers: ($workers | length),
  exited: ([$workers[] | select(.exited)] | length),
  heapMax: highest(.heapMax),
  peakUsed: highest(.peakUsed),
  peakAfterGc: highest(.peakAfterGc),
  footprint: highest(.footprint),
  metaspaceCommitted: highest(.metaspaceCommitted),
  fullPauses: ([$workers[].fullPauses] | add // 0)
}
EOF

# The checks every report goes through before anything of it is used: the jobs of a report of a run, or the one job of
# a report of a job, with every name matched against a pattern and every number checked, as an array of jobs.
read -r -d '' SANITIZE_JQ << 'EOF' || true
def kib: if type == "number" and . >= 0 and . < 1073741824 then floor else null end;
def count: if type == "number" and . >= 0 and . <= 1000000 then floor else 0 end;
def named($re; $max): if type == "string" and length <= $max and test($re) then . else null end;
def task_record:
  select(type == "object")
  | {build: (.build | named("^[A-Za-z0-9][A-Za-z0-9_./-]*$"; 100)),
     task: (.task | named("^:[A-Za-z0-9_.:-]*$"; 250)),
     workers: (.workers | count), exited: (.exited | count),
     heapMax: (.heapMax | kib), peakUsed: (.peakUsed | kib), peakAfterGc: (.peakAfterGc | kib),
     metaspaceCommitted: (.metaspaceCommitted | kib), footprint: (.footprint | kib), fullPauses: (.fullPauses | count)}
  | select(.build != null and .task != null);
def job_record:
  select(type == "object")
  | {job: (.job | named("^[A-Za-z0-9][A-Za-z0-9 .,()/:+-]*$"; 120)),
     tasks: (if (.tasks | type) == "array" then [.tasks[:5000][] | task_record] else [] end)}
  | select(.job != null)
  # One record for each task of a job: a later duplicate is left out.
  | .tasks |= (reduce .[] as $t ({seen: {}, list: []};
      ("\($t.build) \($t.task)") as $k | if .seen[$k] then . else .seen[$k] = true | .list += [$t] end) | .list);
def jobs:
  if type != "object" or .format != 1 then []
  elif (.jobs | type) == "array" then [.jobs[:500][] | job_record]
  elif (.tasks | type) == "array" then [job_record]
  else [] end
  | reduce .[] as $j ({seen: {}, list: []}; if .seen[$j.job] then . else .seen[$j.job] = true | .list += [$j] end)
  | .list;
EOF

# Renders one workflow's section. $cur and $base are arrays of jobs (see SANITIZE_JQ), $base null without a baseline;
# $o holds the options.
read -r -d '' RENDER_JQ << 'EOF' || true
def mib: if . == null then "–" else "\((. / 1024) | round) MiB" end;
def pct($a; $b): if $a == null or $b == null or $b == 0 then null else ($a * 100 / $b | round) end;
def signed: if . > 0 then "+\(.)" elif . < 0 then "−\(-.)" else "±0" end;
def plural($n; $word): "\($n) \($word)\(if $n == 1 then "" else "s" end)";
def key: "\(.job)|\(.build)|\(.task)";
def rows($jobs): [$jobs[] | .job as $j | .tasks[] | . + {job: $j}];
def compared: $base != null;
def link: if $o.runUrl then " ([run](\($o.runUrl)))" else "" end;

rows($cur) as $rows
| (if compared then rows($base) else [] end) as $brows
| (reduce $brows[] as $b ({}; .[$b | key] = $b)) as $bidx
| (reduce $rows[] as $r ({}; .[$r | key] = true)) as $cidx
| (reduce ($base // [])[] as $j ({}; .[$j.job] = true)) as $bjobs
| (reduce $cur[] as $j ({}; .[$j.job] = true)) as $cjobs
| [$rows[] | $bidx[key] as $b
    | (if $b.peakAfterGc != null and .peakAfterGc != null then .peakAfterGc - $b.peakAfterGc else null end) as $delta
    | (if $b.footprint != null and .footprint != null then .footprint - $b.footprint else null end) as $footDelta
    | . + {baseline: $b, delta: $delta, deltaPct: pct($delta; $b.peakAfterGc), limitPct: pct(.peakAfterGc; .heapMax),
           footDelta: $footDelta,
           nodata: (.workers == 0 or (.peakUsed == null and .peakAfterGc == null)),
           early: (.exited < .workers), new: (compared and $bjobs[.job] == true and $b == null)}
    | def grew($d; $was): $d != null and $d >= $o.notableKib and $d * 100 >= $o.notablePercent * $was;
      . + {near: (.limitPct != null and .limitPct >= $o.near),
           up: (grew(.delta; .baseline.peakAfterGc) or grew(.footDelta; .baseline.footprint)),
           down: (((grew(.delta; .baseline.peakAfterGc) or grew(.footDelta; .baseline.footprint)) | not)
                  and ((.delta != null and grew(-.delta; .baseline.peakAfterGc)) or (.footDelta != null and grew(-.footDelta; .baseline.footprint))))}
    | .notable = (.near or .up or .down or .early or .nodata or .new)
  ] as $all
| [$brows[] | select($cjobs[.job] == true and $cidx[key] != true) | {job, build, task, removed: true, notable: true, baseline: .}] as $removed
| [($base // [])[] | select($cjobs[.job] != true) | .job] as $missingJobs
| ($all | map(select(.notable))) as $notable
| ($all | map(select(.notable | not))) as $quiet
| def rank: if .near then 0 elif .up then 1 elif .early then 2 elif .nodata then 3 elif .new then 4 elif .removed then 5 else 6 end;
  def marker: [if .near then "🔴" else empty end, if .up then "📈" else empty end, if .down then "📉" else empty end,
               if .early then "⚠️" else empty end, if .nodata then "❔" else empty end, if .new then "🆕" else empty end,
               if .removed then "➖" else empty end] | join(" ");
  def task_cell: (if .build == "root" then "`\(.task)`" else "`\(.build) \(.task)`" end)
    + (if .early then " ⚠️ \(.workers - .exited) of \(plural(.workers; "JVM")) ended without their exit record" else "" end);
  def after_cell:
    if .removed then "–"
    elif .nodata then (if .workers == 0 then "no test JVM started" else "no data (worker exited)" end)
    elif .peakAfterGc == null then "no collection"
    else "\(.peakAfterGc | mib) (\(.limitPct) %)" + (if .fullPauses > 0 then ", \(plural(.fullPauses; "full GC"))" else "" end) end;
  def footprint_cell:
    (.footprint | mib) + (if compared and .footDelta != null then " (\(((.footDelta / 1024) | round) | signed))" else "" end);
  def change_cell:
    if .removed then "removed"
    elif .new then "new"
    elif .delta == null then "–"
    else "\(((.delta / 1024) | round) | signed) MiB (\(.deltaPct // 0 | signed) %)" end;
  def cells($withJob):
    [marker] + (if $withJob then [.job] else [] end)
    + [task_cell, ((if .removed then .baseline else . end).heapMax | mib), after_cell,
       (if .removed then "–" else .peakUsed | mib end), (if .removed then "–" else .metaspaceCommitted | mib end),
       (if .removed then "–" else footprint_cell end)]
    + (if compared then [(.baseline.peakAfterGc | mib), change_cell] else [] end)
    | "| " + join(" | ") + " |";
  def header($withJob):
    ([""] + (if $withJob then ["Job"] else [] end) + ["Task", "Heap limit", "After GC", "Peak", "Metaspace", "Footprint"]
      + (if compared then ["Baseline", "Change"] else [] end) | "| " + join(" | ") + " |"),
    (["---"] + (if $withJob then ["---"] else [] end) + ["---", "--:", "--:", "--:", "--:", "--:"]
      + (if compared then ["--:", "--:"] else [] end) | "|" + join("|") + "|");
  def count_of(f): $all | map(select(f)) | length;
  ($notable + $removed | sort_by(rank, -(.limitPct // 0), -(.delta // 0), .job, .build, .task)) as $listed
  | ($listed | length) as $count
  | ($o.maxRows // $count) as $max
  | ($all | map(.workers - .exited) | add // 0) as $ended
  | [
      "\($o.heading) \($o.title)",
      "",
      if $o.state == "pending" then "⏳ The run has not finished yet\(link)."
      elif $o.state == "nodata" then "No memory report\(link): the tests did not run, or the run's memory report job did not finish."
      else
        ([ "**\(plural($rows | length; "task"))** in \(plural($cur | length; "job"))",
           if compared then "📈 \(count_of(.up)) grew by ≥ \($o.notablePercent) % and ≥ \($o.notableKib / 1024 | round) MiB" else empty end,
           if compared and count_of(.down) > 0 then "📉 \(count_of(.down)) shrank as much" else empty end,
           "🔴 \(count_of(.near)) at ≥ \($o.near) % of the heap limit after GC",
           if $ended > 0 then "⚠️ \(plural($ended; "JVM")) ended without their exit record" else empty end,
           if count_of(.new) > 0 then "🆕 \(count_of(.new)) new" else empty end,
           if ($removed | length) > 0 then "➖ \($removed | length) removed" else empty end,
           if $o.commit then "commit `\($o.commit[:10])`\(link)" else empty end
         ] | join(" · ")),
        (if $o.baselineMissing then "", "No baseline: no run of this workflow on `\($o.branch // "the target branch")` has a memory report, so nothing is compared."
         elif compared then "", "Compared with the run of "
           + (if $o.baselineCommit then "`\($o.baselineCommit[:10])`" else "the baseline" end)
           + (if $o.branch then " on `\($o.branch)`" else "" end)
           + (if $o.baselineDate then " from \($o.baselineDate[:10])" else "" end)
           + (if $o.baselineUrl then " ([run](\($o.baselineUrl)))" else "" end) + "."
         else empty end),
        (if ($missingJobs | length) > 0 then "", "No report in this run from these jobs of the baseline: \($missingJobs | join(", "))." else empty end),
        (if $o.dropped > 0 then "", "\(plural($o.dropped; "record")) of the report did not pass its checks and are left out." else empty end),
        "",
        (if $count == 0 then "No task has a notable change."
         else
           header(true),
           ($listed[:$max][] | cells(true)),
           (if $count > $max then "", "… and \($count - $max) more tasks with a notable change, listed in the step summary of the run's Test Memory Report job." else empty end)
         end),
        (if ($quiet | length) == 0 then empty
         elif $o.tail == "omit" then
           "", "<details><summary>The tasks closest to their heap limit, of \(plural($quiet | length; "task")) without a notable change</summary>", "",
           header(true),
           ($quiet | sort_by(-(.limitPct // 0), .job, .build, .task)[:10][] | cells(true)),
           "", "The step summary of the run's Test Memory Report job lists every task.", "", "</details>"
         else
           ($quiet | group_by(.job)[] | . as $g
             | "", "<details><summary>\($g[0].job): \(plural($g | length; "task")) without a notable change</summary>", "",
               header(false),
               ($g | sort_by(-(.limitPct // 0), .build, .task)[] | cells(false)),
               "", "</details>")
         end)
      end
    ]
  | .[]
EOF

read -r -d '' LEGEND << EOF || true
<details><summary>How to read this report</summary>

Every test JVM that a Gradle \`Test\` task starts logs its garbage collections; a row is one \`Test\` task of one CI job, with the highest value over the JVMs it started (with \`maxParallelForks\` and \`forkEvery\` a task starts several).

- **Heap limit**: the maximum heap of the test JVM (\`maxHeapSize\`, \`-Xmx\`).
- **After GC**: the most heap still in use right after a young or full collection, its share of the limit, and the full collections the heap needed (not those a test asked for with \`System.gc()\`). This is what has to fit below the limit: a test JVM runs out of memory when its collections cannot bring it down. 🔴 marks a task at ≥ ${NEAR_LIMIT_PERCENT} % of its limit.
- **Peak**: the most heap in use at any time, garbage included. It follows how large the collector lets the young generation grow, so it is often close to the limit without any risk, and it varies a lot between runs.
- **Metaspace**: the memory the JVM took for the classes it loaded. The heap limit does not bound it, so classes that are never unloaded make it grow for as long as the JVM runs.
- **Footprint**: the heap the JVM had taken from the system at its peak plus its metaspace, with its change since the baseline in MiB. It leaves out the code cache, thread stacks, direct buffers and the collector's own structures, so the process is larger still.
- **Baseline** and **Change**: the *After GC* of the same task in the same job of the baseline run, and how much it changed. 📈 and 📉 mark a change of the *After GC* or of the *Footprint* of ≥ ${NOTABLE_PERCENT} % and ≥ $(( NOTABLE_KIB / 1024 )) MiB; smaller differences are usual between two runs of the same code. 🆕 is a task the baseline job did not have, ➖ one it had that this run does not.
- ⚠️ counts the JVMs that ended without the summary a JVM logs when it exits: killed (by the system for lack of memory, or at a timeout) or crashed. Their values reach up to the point they ended. ❔ is a task that started no test JVM.

The baseline is the latest run of the same workflow on the target branch that has a memory report. Values are in MiB of 1024 KiB, as the JVM logs them. To measure locally, run a test task with \`-PtestMemoryReport\`, then \`.github/scripts/test-memory-report.sh collect local build/test-memory.json\` and \`.github/scripts/test-memory-report.sh render build/test-memory.json\`.

</details>
EOF

collect() {
    local job=$1 out=$2
    shift 2
    (( $# > 0 )) || set -- .
    local work task_json log
    work=$(mktemp -d)
    # shellcheck disable=SC2064
    trap "rm -rf '$work'" RETURN
    # A build directory holds many files, and only its test-memory directory is of interest.
    find "$@" \( -name .git -o -name node_modules -o -name .gradle \) -prune -o \
        -type d -path '*/build/*' ! -path '*/build/test-memory*' -prune -o \
        -type f -name task.json -path '*/build/test-memory/*' -print | LC_ALL=C sort > "$work/tasks"
    while IFS= read -r task_json; do
        : > "$work/workers"
        for log in "$(dirname "$task_json")"/gc-*.log; do
            [[ -f "$log" ]] || continue
            jq -nRc "$WORKER_JQ" "$log" >> "$work/workers"
        done
        jq -c --slurpfile workers "$work/workers" "$TASK_JQ" "$task_json"
    done < "$work/tasks" > "$work/records"
    jq -s --arg job "$job" '{format: 1, job: $job, tasks: .}' "$work/records" > "$out"
}

merge() {
    local out=$1
    shift
    jq -s "$SANITIZE_JQ"' {format: 1, jobs: ([.[] | jobs[]] | sort_by(.job))}' "$@" > "$out"
}

render() {
    local baseline='' report='' opts='{}' value
    opt() { opts=$(jq -c --arg k "$1" --arg v "$2" '.[$k] = $v' <<< "$opts"); }
    # Values given on the command line come from the workflow: still, each is written only if it has the form it
    # should have.
    checked() {
        local name=$1 re=$2 v=$3
        if [[ "$v" =~ $re ]]; then opt "$name" "$v"; else echo "::warning title=Test memory report::Ignored the value of $name" >&2; fi
    }
    while (( $# )); do
        case $1 in
            --baseline) baseline=$2; shift 2 ;;
            --workflow) checked title '^[A-Za-z0-9][A-Za-z0-9 ._()-]{0,99}$' "$2"; shift 2 ;;
            --commit) checked commit '^[0-9a-f]{7,40}$' "$2"; shift 2 ;;
            --run-url) checked runUrl '^https://github\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/actions/runs/[0-9]+$' "$2"; shift 2 ;;
            --branch) checked branch '^[A-Za-z0-9][A-Za-z0-9_./-]{0,99}$' "$2"; shift 2 ;;
            --baseline-commit) checked baselineCommit '^[0-9a-f]{7,40}$' "$2"; shift 2 ;;
            --baseline-url) checked baselineUrl '^https://github\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/actions/runs/[0-9]+$' "$2"; shift 2 ;;
            --baseline-date) checked baselineDate '^[0-9]{4}-[0-9]{2}-[0-9]{2}(T[0-9:]{8}Z)?$' "$2"; shift 2 ;;
            --baseline-missing) opt baselineMissing true; shift ;;
            --pending) opt state pending; shift ;;
            --no-data) opt state nodata; shift ;;
            --tail) opt tail "$2"; shift 2 ;;
            --max-rows) value=$2; [[ "$value" =~ ^[0-9]+$ ]] && opts=$(jq -c --argjson v "$value" '.maxRows = $v' <<< "$opts"); shift 2 ;;
            --heading) checked heading '^#{1,4}$' "$2"; shift 2 ;;
            -*) echo "unknown option $1" >&2; return 2 ;;
            *) report=$1; shift ;;
        esac
    done
    local work dropped=0 state
    work=$(mktemp -d)
    # shellcheck disable=SC2064
    trap "rm -rf '$work'" RETURN
    # The reports go to jq as files: a report can be larger than one command line argument may be.
    echo '[]' > "$work/cur.json"
    echo 'null' > "$work/base.json"
    state=$(jq -r '.state // "report"' <<< "$opts")
    if [[ "$state" == report ]]; then
        [[ -n "$report" ]] || { echo "render needs a report" >&2; return 2; }
        report_jobs "$report" > "$work/cur.json"
        dropped=$(( $(raw_count "$report") - $(jq '[.[].tasks | length] | add // 0' "$work/cur.json") ))
        if [[ -n "$baseline" ]]; then report_jobs "$baseline" > "$work/base.json"; fi
    fi
    jq -nr --slurpfile cur "$work/cur.json" --slurpfile base "$work/base.json" \
        --argjson o "$(jq -c --argjson near "$NEAR_LIMIT_PERCENT" --argjson pct "$NOTABLE_PERCENT" \
            --argjson kib "$NOTABLE_KIB" --argjson dropped "$dropped" \
            '{heading: "###", title: "Test memory"} + . + {near: $near, notablePercent: $pct, notableKib: $kib, dropped: (if $dropped > 0 then $dropped else 0 end)}
             | .baselineMissing = (.baselineMissing == "true")' <<< "$opts")" \
        '$cur[0] as $cur | $base[0] as $base | '"$RENDER_JQ"
}

# The jobs of a report that pass the checks; an unreadable report has none.
report_jobs() {
    jq -c "$SANITIZE_JQ"' jobs' "$1" 2> /dev/null || echo '[]'
}

# How many task records a report holds, checked or not.
raw_count() {
    jq '[if (.jobs | type) == "array" then .jobs[]? else . end | .tasks? | if type == "array" then length else 0 end] | add // 0' "$1" 2> /dev/null || echo 0
}

command=${1:-}
shift || true
case $command in
    collect) collect "$@" ;;
    merge) merge "$@" ;;
    render) render "$@" ;;
    legend) echo "$LEGEND" ;;
    *) echo "usage: $0 collect|merge|render|legend ..." >&2; exit 2 ;;
esac
