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

# The test memory report: reads the garbage collection logs the test JVMs and the compiler daemons of a Gradle build
# write when the build runs with -PtestMemoryReport or GRAILS_TEST_MEMORY_REPORT=true (see
# gradle/test-memory.settings.gradle), and renders them, compared with an earlier run, as Markdown. See the "Test memory
# report" section of AGENTS.md.
#
#   collect <job> <out.json> [<dir>...]  Reads build/test-memory/<task>/ of every Test task and build/compile-memory/ of
#                                        every build under the directories (default: .) into one report of the job.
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

# A change of the heap left after collections of a compiler, or of the committed metaspace of any row, counts as
# notable when it is at least this many percent and KiB. Three CI runs of the same code differed by at most 15 MiB in
# the metaspace of a test task. The footprint marks nothing: the heap a JVM commits follows the collector's sizing,
# which differs between runs of the same code.
NOTABLE_PERCENT=10
NOTABLE_KIB=$(( 32 * 1024 ))
# The heap left after collections of a test task counts as changed from this many percent and KiB on: in the same
# three runs it differed by at least 10 % and 32 MiB in 63 of 3252 comparisons, and by at least 20 % and 64 MiB in 16,
# most of them the integration tests of the functional jobs, which run a Grails application.
NOTABLE_TEST_PERCENT=20
NOTABLE_TEST_KIB=$(( 64 * 1024 ))
# The full collections the heap needed are compared too: a JVM at its limit keeps the same heap after collections when
# its tests grow, and needs more full collections instead. A change of their number counts as notable when it is at
# least this many and at least doubles, or halves: the same job of three runs of the same code needed 7, 7 and 8, 14, 13
# and 10, and 0, 1 and 2 of them.
NOTABLE_FULL_GCS=3
# A task is near its limit when the heap left after a collection reached this many percent of its maximum heap.
NEAR_LIMIT_PERCENT=90

# One JVM's garbage collection log, as written with -Xlog:gc,gc+init,gc+metaspace,gc+exit*, read into its peaks, from
# the time $since in milliseconds on if it is not null.
# A pause line gives the heap used before and after it and the heap committed, in whole MiB; the init lines give the
# maximum heap; the metaspace lines its use and commitment; and the heap summary the JVM writes when it exits gives the
# heap and metaspace at exit, and shows that the JVM ended normally. G1, Parallel and Serial write these lines; another
# collector leaves the peaks empty.
read -r -d '' WORKER_JQ << 'EOF' || true
def kib($n; $u): ($n | tonumber) * ({"K": 1, "M": 1024, "G": 1048576}[$u]);
def first_match($re): [capture($re)][0];
def top($a; $b): if $a == null then $b elif $b == null then $a elif $a > $b then $a else $b end;
# The decorations come first, in brackets: the last one is the tags, and one ending in ms, if any, the time.
reduce (inputs | first_match("^(?<dec>(?:\\[[^\\]]*\\])+) (?<msg>.*)$") // empty
        | .tags = (.dec | first_match("\\[(?<t>[^\\]]*)\\]$") | .t | gsub(" "; ""))
        | .ms = (.dec | first_match("\\[(?<m>\\d+)ms\\]") | if . == null then null else .m | tonumber end)) as $l (
  {heapMax: null, peakUsed: null, peakAfterGc: null, peakAfterGcAt: null, lastAfterGc: null, peakCommitted: null,
   metaspaceCommitted: null, fullPauses: 0, collections: 0, startedAt: null, exited: false, exitUsed: 0, exitCommitted: 0,
   cpus: null, memory: null};
  .startedAt //= $l.ms
  # A compiler daemon may have served earlier builds: only what it logged from $since on counts.
  | if $since != null and $l.ms != null and $l.ms < $since and ($l.tags == "gc" or $l.tags == "gc,metaspace") then .
  elif $l.tags == "gc" then
    ($l.msg | first_match("^GC\\(\\d+\\) (?<kind>Pause .*?) (?<b>\\d+)(?<bu>[KMG])->(?<a>\\d+)(?<au>[KMG])\\((?<c>\\d+)(?<cu>[KMG])\\)")) as $p
    | if $p then
        .collections += 1
        | .peakUsed = top(.peakUsed; kib($p.b; $p.bu))
        | .peakCommitted = top(.peakCommitted; kib($p.c; $p.cu))
        # Remark and Cleanup collect nothing, so only what a young or full collection leaves counts.
        | if ($p.kind | test("^Pause (Young|Full)")) then
            kib($p.a; $p.au) as $after
            | .lastAfterGc = $after
            | if .peakAfterGc == null or $after > .peakAfterGc then .peakAfterGc = $after | .peakAfterGcAt = $l.ms else . end
          else . end
        # A full collection the heap needed, not one a test asked for with System.gc().
        | if ($p.kind | startswith("Pause Full")) and ($p.kind | contains("System.gc()") | not) then .fullPauses += 1 else . end
      else . end
  elif $l.tags == "gc,init" then
    ($l.msg | first_match("^(Heap )?Max Capacity: (?<n>\\d+)(?<u>[KMG])")) as $m
    | ($l.msg | first_match("^CPUs: \\d+ total, (?<n>\\d+) available")) as $cpus
    | ($l.msg | first_match("^Memory: (?<n>\\d+)(?<u>[KMG])")) as $memory
    | if $m then .heapMax = kib($m.n; $m.u)
      elif $cpus then .cpus = ($cpus.n | tonumber)
      elif $memory then .memory = kib($memory.n; $memory.u)
      else . end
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
  kind: "test",
  workers: ($workers | length),
  exited: ([$workers[] | select(.exited)] | length),
  heapMax: highest(.heapMax),
  peakUsed: highest(.peakUsed),
  peakAfterGc: highest(.peakAfterGc),
  footprint: highest(.footprint),
  metaspaceCommitted: highest(.metaspaceCommitted),
  fullPauses: ([$workers[].fullPauses] | add // 0),
  cpus: highest(.cpus),
  memory: highest(.memory)
}
EOF

# The compilers of a build, one row for each (groovyc, javac): $daemons are the peaks of its daemons, $windows when each
# of its compile tasks ran. The daemon whose heap after GC came closest to its limit stands for the compiler; the others
# only add to the peaks. The compile tasks whose window held that daemon's highest heap after GC are named with it: a
# daemon runs one compile at a time, but the daemons run in parallel and a log does not say which compile a collection
# belonged to, so this names every compile that ran at that moment.
read -r -d '' COMPILE_JQ << 'EOF' || true
# A daemon of this build started after it began or collected during it.
[$daemons[] | select(.collections > 0 or (.startedAt != null and .startedAt >= $since))] as $daemons
| [$windows[] | select(.build == $since)] as $windows
| def highest(f): [$daemons[] | f] | max;
if ($daemons | length) == 0 then empty else
  ($daemons | map(select(.peakAfterGc != null and .heapMax != null and .heapMax > 0))
    | sort_by(.peakAfterGc / .heapMax) | last) as $top
  | {
      build: $build,
      task: $compiler,
      kind: "compile",
      workers: ($daemons | length),
      exited: ([$daemons[] | select(.exited)] | length),
      heapMax: ($top.heapMax // highest(.heapMax)),
      peakUsed: highest(.peakUsed),
      peakAfterGc: $top.peakAfterGc,
      lastAfterGc: $top.lastAfterGc,
      footprint: highest(.footprint),
      metaspaceCommitted: highest(.metaspaceCommitted),
      fullPauses: ([$daemons[].fullPauses] | add // 0),
      cpus: highest(.cpus),
      memory: highest(.memory),
      compiles: ($windows | length),
      # Which compile tasks ran, as a checksum of their paths: the daemons of two runs did comparable work only when the
      # same compiles ran in both, and not some of them from the build cache in one.
      compilesId: ([$windows[].task | strings] | sort | join("\n") | reduce explode[] as $c (0; (. * 31 + $c) % 1000000007)),
      during: (if $top.peakAfterGcAt == null then [] else
        [$windows[] | select(.start != null and .start <= $top.peakAfterGcAt and (.end == null or .end >= $top.peakAfterGcAt)) | .task]
        | sort end)
    }
end
EOF

# The checks every report goes through before anything of it is used: the jobs of a report of a run, or the one job of
# a report of a job, with every name matched against a pattern and every number checked, as an array of jobs.
read -r -d '' SANITIZE_JQ << 'EOF' || true
def kib: if type == "number" and . >= 0 and . < 1073741824 then floor else null end;
def count: if type == "number" and . >= 0 and . <= 1000000 then floor else 0 end;
def named($re; $max): if type == "string" and length <= $max and test($re) then . else null end;
def task_path: named("^:[A-Za-z0-9_.:-]*$"; 250);
# A report written before compile rows existed has test rows only, without a kind.
def task_record:
  select(type == "object")
  | (if .kind == null then "test" else .kind end) as $kind
  | {kind: (if $kind == "test" or $kind == "compile" then $kind else null end),
     build: (.build | named("^[A-Za-z0-9][A-Za-z0-9_./-]*$"; 100)),
     task: (if $kind == "compile" then .task | named("^(groovyc|javac)$"; 10) else .task | task_path end),
     workers: (.workers | count), exited: (.exited | count),
     heapMax: (.heapMax | kib), peakUsed: (.peakUsed | kib), peakAfterGc: (.peakAfterGc | kib),
     metaspaceCommitted: (.metaspaceCommitted | kib), footprint: (.footprint | kib), fullPauses: (.fullPauses | count),
     lastAfterGc: (.lastAfterGc | kib), compiles: (.compiles | count),
     compilesId: (.compilesId | if type == "number" and . >= 0 and . < 1000000007 then floor else null end),
     cpus: (.cpus | if type == "number" and . >= 1 and . <= 100000 then floor else null end), memory: (.memory | kib),
     during: (if (.during | type) == "array" then [.during[:5][] | task_path | select(. != null)] else [] end)}
  | select(.kind != null and .build != null and .task != null);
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
def compiler: .kind == "compile";
# A job name comes from the workflow file of the run, which a pull request can change, and may hold a URL: GitHub makes a
# link of a URL in text, but never of one in a code span, and a name holds no backquote. In the <summary> of a block,
# which is HTML, GitHub links nothing.
def code: "`\(.)`";
def job_name: .job | code;

rows($cur) as $rows
| (if compared then rows($base) else [] end) as $brows
| (reduce $brows[] as $b ({}; .[$b | key] = $b)) as $bidx
| (reduce $rows[] as $r ({}; .[$r | key] = true)) as $cidx
| (reduce ($base // [])[] as $j ({}; .[$j.job] = true)) as $bjobs
| (reduce $cur[] as $j ({}; .[$j.job] = true)) as $cjobs
| [$rows[] | $bidx[key] as $b
    # A compiler row is compared only when the same compile tasks ran in both runs: when some of them came from the
    # build cache, or were up to date, in one run, its daemons did other work.
    | ($b != null and compiler and (.compilesId == null or .compilesId != $b.compilesId)) as $otherWork
    # A JVM sizes its heap from the memory of the machine, and a runner label does not always give a machine of the
    # same size, so the footprint's change is shown only when both runs logged the same memory and processors.
    | ($b != null and .cpus != null and $b.cpus != null and (.cpus != $b.cpus or .memory != $b.memory)) as $otherMachine
    | (if $otherWork then null else $b end) as $same
    | (if $same.peakAfterGc != null and .peakAfterGc != null then .peakAfterGc - $same.peakAfterGc else null end) as $delta
    | (if $same.footprint != null and .footprint != null and ($otherMachine | not) then .footprint - $same.footprint else null end) as $footDelta
    | (if $same.metaspaceCommitted != null and .metaspaceCommitted != null then .metaspaceCommitted - $same.metaspaceCommitted else null end) as $metaDelta
    | (.peakUsed == null and .peakAfterGc == null) as $empty
    | . + {baseline: $b, delta: $delta, deltaPct: pct($delta; $b.peakAfterGc), limitPct: pct(.peakAfterGc; .heapMax),
           footDelta: $footDelta, metaDelta: $metaDelta, otherWork: $otherWork, otherMachine: $otherMachine,
           # A compiler daemon may live on after the build, as a Java compiler daemon does, so it has no exit record
           # to miss; one that collected nothing ran only small compiles.
           nodata: ((compiler | not) and (.workers == 0 or $empty)),
           early: ((compiler | not) and .exited < .workers),
           # A compile task that ran in one run and came from the build cache in the other is no new or gone compiler.
           new: (compared and (compiler | not) and $bjobs[.job] == true and $b == null)}
    | def changed($d; $was; $pct; $kib): $d != null and $d >= $kib and $d * 100 >= $pct * $was;
      # A test task needs a larger change of its heap after GC; a compiler keeps the lower limits, so that a compile
      # that needs more memory shows, at the cost of the rows its scheduling moves between runs of the same code.
      def heap_grew($d; $was): if compiler then changed($d; $was; $o.notablePercent; $o.notableKib)
                               else changed($d; $was; $o.notableTestPercent; $o.notableTestKib) end;
      def meta_grew($d; $was): changed($d; $was; $o.notablePercent; $o.notableKib);
      # More full collections: at least as many more as notable, and at least twice as many.
      def more_full($now; $was): $now != null and $was != null and $now - $was >= $o.notableFullGcs and $now >= 2 * $was;
      # The footprint marks nothing.
      (heap_grew(.delta; .baseline.peakAfterGc) or meta_grew(.metaDelta; .baseline.metaspaceCommitted)
       or more_full(.fullPauses; .baseline.fullPauses)) as $grew
      | (heap_grew(if .delta == null then null else -.delta end; .baseline.peakAfterGc)
         or meta_grew(if .metaDelta == null then null else -.metaDelta end; .baseline.metaspaceCommitted)
         or more_full(.baseline.fullPauses; .fullPauses)) as $shrank
      | . + {near: (.limitPct != null and .limitPct >= $o.near),
             up: ((.otherWork | not) and $grew),
             down: ((.otherWork | not) and ($grew | not) and $shrank)}
    | .notable = (.near or .up or .down or .early or .nodata or .new)
  ] as $all
| [$brows[] | select((.kind != "compile") and $cjobs[.job] == true and $cidx[key] != true)
    | {job, build, task, kind, removed: true, notable: true, baseline: .}] as $removed
| [($base // [])[] | select($cjobs[.job] != true) | .job] as $missingJobs
| ($all | map(select(.notable))) as $notable
| ($all | map(select(.notable | not))) as $quiet
  # The rows compared with the baseline come first, the largest increase of the heap after GC first, in MiB and then
  # in percent; then the rows without a baseline value, those near their limit first.
| def order: if .delta != null then [0, -.delta, -(.deltaPct // 0)] else [1, (if .near then 0 else 1 end), -(.limitPct // 0)] end;
  def ordered: sort_by(order, .job, .build, .task);
  def marker: [if .near then "🔴" else empty end, if .up then "📈" else empty end, if .down then "📉" else empty end,
               if .early then "⚠️" else empty end, if .nodata then "❔" else empty end, if .new then "🆕" else empty end,
               if .removed then "➖" else empty end] | join(" ");
  def where: if .build == "root" then "" else "\(.build) " end;
  def task_cell:
    if compiler then
      (if .build == "root" then "" else "`\(.build)` " end) + "\(if .task == "groovyc" then "Groovy" else "Java" end) compiler"
      + (if .removed then "" else ", \(plural(.workers; "daemon")), \(plural(.compiles; "compile"))" end)
      + (if (.during | length) > 0 then ", at its highest while " + (.during | map("`\(.)`") | join(", ")) + " ran" else "" end)
    else
      "`\(where)\(.task)`"
      + (if .early then " ⚠️ \(.workers - .exited) of \(plural(.workers; "JVM")) ended without their exit record" else "" end)
    end;
  def after_cell:
    if .removed then "–"
    elif .nodata then (if .workers == 0 then "no test JVM started" else "no data (worker exited)" end)
    elif .peakAfterGc == null then "no collection"
    else "\(.peakAfterGc | mib) (\(.limitPct) %)" + (if .fullPauses > 0 then ", \(plural(.fullPauses; "full GC"))" else "" end) end;
  def end_cell:
    if (compiler | not) or .removed or .lastAfterGc == null then "–"
    else "\(.lastAfterGc | mib) in use, \((if .heapMax == null then null else .heapMax - .lastAfterGc end) | mib) free" end;
  def in_mib: (. / 1024) | round | signed;
  def metaspace_cell:
    (.metaspaceCommitted | mib) + (if compared and .metaDelta != null then " (\(.metaDelta | in_mib))" else "" end);
  def footprint_cell:
    (.footprint | mib) + (if compared and .footDelta != null then " (\(.footDelta | in_mib))"
                          elif .otherMachine then " (other machine)" else "" end);
  def change_cell:
    if .removed then "removed"
    elif .new then "new"
    elif .otherWork then "not compared: other compiles ran"
    elif .delta == null then "–"
    else "\(((.delta / 1024) | round) | signed) MiB (\(.deltaPct // 0 | signed) %)"
      + (if .baseline.fullPauses != .fullPauses then ", \(.baseline.fullPauses) → \(plural(.fullPauses; "full GC"))" else "" end) end;
  def cells($withJob):
    [marker, (if compiler then "compile" else "test" end)] + (if $withJob then [job_name] else [] end)
    + [task_cell, ((if .removed then .baseline else . end).heapMax | mib), after_cell,
       (if .removed then "–" else .peakUsed | mib end), (if .removed then "–" else metaspace_cell end),
       (if .removed then "–" else footprint_cell end), end_cell]
    + (if compared then [(.baseline.peakAfterGc | mib), change_cell] else [] end)
    | "| " + join(" | ") + " |";
  def header($withJob):
    (["", "Kind"] + (if $withJob then ["Job"] else [] end)
      + ["Task", "Heap limit", "After GC", "Peak", "Metaspace", "Footprint", "At the end"]
      + (if compared then ["Baseline", "Change"] else [] end) | "| " + join(" | ") + " |"),
    (["---", "---"] + (if $withJob then ["---"] else [] end) + ["---", "--:", "--:", "--:", "--:", "--:", "--:"]
      + (if compared then ["--:", "--:"] else [] end) | "|" + join("|") + "|");
  def count_of(f): $all | map(select(f)) | length;
  def short: "\(job_name) · `\(where)\(.task)` · \(.peakAfterGc | mib) of \(.heapMax | mib) (\(.limitPct) %)";
  ($notable + $removed | ordered) as $listed
  | ($listed | length) as $count
  | ($o.maxRows // $count) as $max
  | ($listed[$max:] | map(select(.near))) as $cutNear
  | ($all | map(select(compiler | not) | .workers - .exited) | add // 0) as $ended
  | [
      "\($o.heading) \($o.title)",
      "",
      if $o.state == "pending" then "⏳ The run has not finished yet\(link)."
      elif $o.state == "nodata" then "No memory report\(link): the tests did not run, or the run's memory report job did not finish."
      else
        ([ "**\(plural(count_of(compiler | not); "test task"))** and **\(plural(count_of(compiler); "compiler"))** in \(plural($cur | length; "job"))",
           if compared then "📈 \(count_of(.up)) grew in heap after GC, metaspace or full GCs" else empty end,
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
        (if ($missingJobs | length) > 0 then "", "No report in this run from these jobs of the baseline: \($missingJobs | map(code) | join(", "))." else empty end),
        (if $o.dropped > 0 then "", "\(plural($o.dropped; "record")) of the report did not pass its checks and are left out." else empty end),
        "",
        (if $count == 0 then "No task or compiler has a notable change."
         else
           header(true),
           ($listed[:$max][] | cells(true)),
           (if ($cutNear | length) > 0 then
              "", "Also at ≥ \($o.near) % of the heap limit after GC, beyond the rows above:", "",
              ($cutNear[] | "- " + short)
            else empty end),
           (if $count > $max then "", "… and \($count - $max) more rows with a notable change, listed in the step summary of the run's Test Memory Report job." else empty end)
         end),
        (if ($quiet | length) == 0 then empty
         elif $o.tail == "omit" then
           "", "<details><summary>The rows closest to their heap limit, of \(plural($quiet | length; "row")) without a notable change</summary>", "",
           header(true),
           ($quiet | sort_by(-(.limitPct // 0), .job, .build, .task)[:10][] | cells(true)),
           "", "The step summary of the run's Test Memory Report job lists every row.", "", "</details>"
         else
           ($quiet | group_by(.job)[] | . as $g
             | "", "<details><summary>\($g[0].job): \(plural($g | length; "row")) without a notable change</summary>", "",
               header(false),
               ($g | ordered[] | cells(false)),
               "", "</details>")
         end)
      end
    ]
  | .[]
EOF

read -r -d '' LEGEND << EOF || true
<details><summary>How to read this report</summary>

Every test JVM that a Gradle \`Test\` task starts, and every compiler daemon that compiles Groovy or forked Java, logs its garbage collections. A row of kind **test** is one \`Test\` task of one CI job, with the highest value over the JVMs it started (with \`maxParallelForks\` and \`forkEvery\` a task starts several). A row of kind **compile** is the Groovy or the Java compiler of one build in one CI job: the highest values over the daemons its compile tasks shared, how many daemons and compiles there were, and the compile tasks that ran when the daemon that came closest to its limit was at its highest. That names several compiles when they ran in parallel, as a log does not say which compile a collection belonged to; and a daemon serves one compile after another, so a compile starts from what the compiles before it left in the daemon.

- **Heap limit**: the maximum heap of the JVM, its \`-Xmx\` (\`maxHeapSize\` of a test task; for a compiler, its fork options).
- **After GC**: the most heap still in use right after a young or full collection, its share of the limit, and the full collections the heap needed (not those asked for with \`System.gc()\`). This is what has to fit below the limit: a JVM runs out of memory when its collections cannot bring it down. 🔴 marks a row at ≥ ${NEAR_LIMIT_PERCENT} % of its limit.
- **Peak**: the most heap in use at any time, garbage included. It follows how large the collector lets the young generation grow, so it is often close to the limit without any risk, and it varies a lot between runs.
- **Metaspace**: the memory the JVM took for the classes it loaded, with its change since the baseline in MiB. The heap limit does not bound it, so classes that are never unloaded make it grow for as long as the JVM runs.
- **Footprint**: the heap the JVM had taken from the system at its peak plus its metaspace, with its change since the baseline in MiB. It leaves out the code cache, thread stacks, direct buffers and the collector's own structures, so the process is larger still.
- **At the end**, for a compiler: the heap in use after the last collection of that daemon in the build, and how much of the limit was then free. A log has values only at collections, so this is the value after the last one, and "–" when there was none; nothing forces a collection.
- **Baseline** and **Change**: the *After GC* of the same row in the same job of the baseline run, and how much it changed, with the full collections of both runs when their number changed. 📈 and 📉 mark a change of the *After GC* of ≥ ${NOTABLE_TEST_PERCENT} % and ≥ $(( NOTABLE_TEST_KIB / 1024 )) MiB for a test task and of ≥ ${NOTABLE_PERCENT} % and ≥ $(( NOTABLE_KIB / 1024 )) MiB for a compiler, of the *Metaspace* of ≥ ${NOTABLE_PERCENT} % and ≥ $(( NOTABLE_KIB / 1024 )) MiB, or of the full collections to at least twice or at most half as many and by ≥ ${NOTABLE_FULL_GCS}. Smaller differences are usual between two runs of the same code: in three CI runs of it, the *After GC* of a test task differed by up to hundreds of MiB, mostly in the integration tests of the functional jobs, which run a Grails application, and its *Metaspace* by at most 15 MiB. The full collections are compared because a JVM at its limit keeps its *After GC* when its tests grow, and needs more full collections instead. The *Footprint* shows its change and marks nothing, as the heap a JVM commits follows the collector's sizing, which differs between runs of the same code. A compiler row is compared only when the same compile tasks ran in both runs: when some came from the build cache, or were up to date, in one of them, its daemons did other work. The change of the *Footprint* is shown only when both runs had a machine with the same memory and processors, as a JVM sizes its heap from the memory, and a runner label does not always give a machine of the same size. 🆕 is a test task the baseline job did not have, ➖ one it had that this run does not; a compiler is neither, as its compiles may come from the build cache in one run and not in the other.
- ⚠️ counts the test JVMs that ended without the summary a JVM logs when it exits: killed (by the system for lack of memory, or at a timeout) or crashed. Their values reach up to the point they ended. A compiler daemon may live on after the build, as a Java compiler daemon does, so it is not counted. ❔ is a task that started no test JVM.
- **Order**: the rows compared with the baseline come first, the largest increase of the *After GC* first, in MiB and then in percent, so the decreases come last among them; then the rows without a baseline value, those near their limit first. A table cut to fit a comment keeps this order, and lists below it the rows near their limit that the cut left out.

The baseline is the latest run of the same workflow on the target branch that has a memory report. Values are in MiB of 1024 KiB, as the JVM logs them. To measure locally, run a test or compile task with \`-PtestMemoryReport\`, then \`.github/scripts/test-memory-report.sh collect local build/test-memory.json\` and \`.github/scripts/test-memory-report.sh render build/test-memory.json\`.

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
    # A build directory holds many files, and only its test-memory and compile-memory directories are of interest.
    find "$@" \( -name .git -o -name node_modules -o -name .gradle \) -prune -o \
        -type d -path '*/build/*' ! -path '*/build/test-memory*' ! -path '*/build/compile-memory*' -prune -o \
        -type f \( -path '*/build/test-memory/*/task.json' -o -path '*/build/compile-memory/build.json' \) -print \
        | LC_ALL=C sort > "$work/found"
    grep '/test-memory/' "$work/found" > "$work/tasks" || true
    grep '/compile-memory/' "$work/found" > "$work/compilers" || true
    while IFS= read -r task_json; do
        : > "$work/workers"
        for log in "$(dirname "$task_json")"/gc-*.log; do
            [[ -f "$log" ]] || continue
            jq -nRc --argjson since null "$WORKER_JQ" "$log" >> "$work/workers"
        done
        jq -c --slurpfile workers "$work/workers" "$TASK_JQ" "$task_json"
    done < "$work/tasks" > "$work/records"
    local build_json dir build compiler window since
    while IFS= read -r build_json; do
        dir=$(dirname "$build_json")
        build=$(jq -r '.build // empty' "$build_json")
        for compiler in groovyc javac; do
            : > "$work/windows"
            for window in "$dir/tasks/$compiler"_*.json; do
                [[ -f "$window" ]] && jq -c . "$window" >> "$work/windows"
            done
            # The windows name the start of their build; the latest build is the one reported.
            since=$(jq -s '[.[].build | numbers] | max' "$work/windows")
            [[ "$since" =~ ^[0-9]+$ ]] || continue
            : > "$work/workers"
            for log in "$dir/$compiler"-*.log; do
                [[ -f "$log" ]] || continue
                jq -nRc --argjson since "$since" "$WORKER_JQ" "$log" >> "$work/workers"
            done
            jq -nc --arg build "$build" --arg compiler "$compiler" --argjson since "$since" \
                --slurpfile daemons "$work/workers" --slurpfile windows "$work/windows" "$COMPILE_JQ"
        done
    done < "$work/compilers" >> "$work/records"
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
            # The name of the workflow is the heading of its section, and a pull request can change it: without a dot, a
            # colon or an @, GitHub makes no link of it.
            --workflow) checked title '^[A-Za-z0-9][A-Za-z0-9 _()-]{0,99}$' "$2"; shift 2 ;;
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
            --argjson kib "$NOTABLE_KIB" --argjson testPct "$NOTABLE_TEST_PERCENT" --argjson testKib "$NOTABLE_TEST_KIB" \
            --argjson full "$NOTABLE_FULL_GCS" --argjson dropped "$dropped" \
            '{heading: "###", title: "Test and compiler memory"} + . + {near: $near, notablePercent: $pct, notableKib: $kib,
              notableTestPercent: $testPct, notableTestKib: $testKib, notableFullGcs: $full, dropped: (if $dropped > 0 then $dropped else 0 end)}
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
