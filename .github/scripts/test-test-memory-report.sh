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

# Tests test-memory-report.sh (reading the garbage collection logs of test JVMs, merging, rendering) and
# test-memory-github.sh (finding the baseline, writing the pull request comment), the second with a stand-in for gh
# that answers from files and records what it is asked. The garbage collection logs are lines the JVMs of JDK 17 and
# JDK 25 wrote. Needs bash, jq, zip and unzip.
set -u
here=$(cd "$(dirname "$0")" && pwd)
report="$here/test-memory-report.sh"
github="$here/test-memory-github.sh"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

failures=0 checks=0
pass() { checks=$((checks + 1)); echo "ok   $1"; }
fail() { checks=$((checks + 1)); failures=$((failures + 1)); echo "FAIL $1"; }
# check <name> <command...>: the command succeeds.
check() { local name=$1; shift; if "$@"; then pass "$name"; else fail "$name"; fi; }
# has <file> <text>: the file holds the text, literally.
has() { grep -qF -- "$2" "$1"; }
lacks() { ! grep -qF -- "$2" "$1"; }
# field <json file> <jq path> <expected>
field() { [[ "$(jq -r "$2" "$1")" == "$3" ]] || { echo "     $2 is $(jq -r "$2" "$1"), not $3" >&2; return 1; }; }

# The garbage collection logs, as the JVMs write them with -Xlog:gc,gc+init,gc+metaspace,gc+exit*.
g1_jdk17() {
    cat << 'EOF'
[0.006s][info][gc] Using G1
[0.007s][info][gc,init] Version: 17.0.18+10-LTS (release)
[0.007s][info][gc,init] CPUs: 4 total, 4 available
[0.007s][info][gc,init] Memory: 16G
[0.007s][info][gc,init] Heap Max Capacity: 768M
[0.009s][info][gc,metaspace] CDS archive(s) mapped at: [0x0000009000000000-0x0000009000bc4000-0x0000009000bc4000), size 12337152, SharedBaseAddress: 0x0000009000000000, ArchiveRelocationMode: 1.
[0.477s][info][gc,metaspace] GC(0) Metaspace: 11522K(11776K)->11522K(11776K) NonClass: 10083K(10240K)->10083K(10240K) Class: 1438K(1536K)->1438K(1536K)
[0.477s][info][gc          ] GC(0) Pause Young (Normal) (G1 Evacuation Pause) 51M->9M(256M) 3.231ms
[0.964s][info][gc          ] GC(3) Concurrent Mark Cycle
[0.967s][info][gc          ] GC(3) Pause Remark 300M->290M(512M) 0.892ms
[0.968s][info][gc          ] GC(3) Pause Cleanup 291M->291M(512M) 0.036ms
[0.969s][info][gc          ] GC(3) Concurrent Mark Cycle 4.679ms
[1.099s][info][gc,metaspace] GC(4) Metaspace: 24852K(25344K)->24852K(25344K) NonClass: 21296K(21568K)->21296K(21568K) Class: 3556K(3776K)->3556K(3776K)
[1.099s][info][gc          ] GC(4) Pause Young (Normal) (G1 Preventive Collection) 244M->117M(512M) 1.791ms
[1.200s][info][gc          ] GC(5) Pause Full (System.gc()) 200M->100M(512M) 30.123ms
[1.394s][info][gc,heap,exit] Heap
[1.394s][info][gc,heap,exit]  garbage-first heap   total 524288K, used 203776K [0x0000007000800000, 0x0000007040800000)
[1.394s][info][gc,heap,exit]   region size 1024K, 24 young (24576K), 3 survivors (3072K)
[1.394s][info][gc,heap,exit]  Metaspace       used 28094K, committed 28736K, reserved 1114112K
[1.394s][info][gc,heap,exit]   class space    used 3954K, committed 4224K, reserved 1048576K
EOF
}
g1_jdk25() {
    cat << 'EOF'
[0.007s][info][gc,init] CardTable entry size: 512
[0.007s][info][gc     ] Using G1
[0.008s][info][gc,init] Version: 25.0.4+9-LTS (release)
[0.008s][info][gc,init] CPUs: 4 total, 4 available
[0.008s][info][gc,init] Memory: 16384M
[0.008s][info][gc,init] Heap Max Capacity: 768M
[0.278s][info][gc,metaspace] GC(0) Metaspace: 9790K(9984K)->9790K(9984K) NonClass: 8600K(8704K)->8600K(8704K) Class: 1190K(1280K)->1190K(1280K)
[0.278s][info][gc          ] GC(0) Pause Young (Normal) (G1 Evacuation Pause) 400M->150M(600M) 2.861ms
[0.300s][info][gc,metaspace] GC(1) Metaspace: 9790K(9984K)->9790K(9984K) NonClass: 8600K(8704K)->8600K(8704K) Class: 1190K(1280K)->1190K(1280K)
[0.300s][info][gc          ] GC(1) Pause Full (G1 Compaction Pause) 500M->160M(600M) 20.100ms
[0.447s][info][gc,exit     ] Heap
[0.447s][info][gc,exit     ]  garbage-first heap   total reserved 786432K, committed 614400K, used 184320K [0x0000000124000000, 0x000000012c000000)
[0.447s][info][gc,exit     ]   region size 1024K, 19 young (19456K), 6 survivors (6144K)
[0.447s][info][gc,exit     ]  Metaspace       used 9794K, committed 9984K, reserved 1114112K
[0.447s][info][gc,exit     ]   class space    used 1194K, committed 1280K, reserved 1048576K
EOF
}
serial_jdk17() {
    cat << 'EOF'
[0.004s][info][gc] Using Serial
[0.004s][info][gc,init] Heap Max Capacity: 64M
[0.100s][info][gc,metaspace] GC(0) Metaspace: 9000K(9600K)->9000K(9600K) NonClass: 8000K(8320K)->8000K(8320K) Class: 1000K(1280K)->1000K(1280K)
[0.100s][info][gc          ] GC(0) Pause Young (Allocation Failure) 17M->2M(61M) 3.600ms
[0.381s][info][gc,heap,exit] Heap
[0.381s][info][gc,heap,exit]  def new generation   total 19648K, used 10000K [0x0000000123000000, 0x0000000124550000, 0x0000000124550000)
[0.381s][info][gc,heap,exit]   eden space 17472K,  57% used [0x0000000123000000, 0x0000000124102a70, 0x0000000124110000)
[0.381s][info][gc,heap,exit]  tenured generation   total 43712K, used 20000K [0x0000000124550000, 0x0000000127000000, 0x0000000127000000)
[0.381s][info][gc,heap,exit]    the space 43712K,  45% used [0x0000000124550000, 0x0000000126f69650, 0x0000000126f69800, 0x0000000127000000)
[0.381s][info][gc,heap,exit]  Metaspace       used 9332K, committed 9600K, reserved 1114112K
[0.381s][info][gc,heap,exit]   class space    used 1139K, committed 1280K, reserved 1048576K
EOF
}
# A JVM that was killed: its log ends without the heap summary of its exit.
parallel_jdk25_killed() {
    cat << 'EOF'
[0.005s][info][gc          ] Using Parallel
[0.006s][info][gc,init     ] Heap Max Capacity: 512M
[0.100s][info][gc,metaspace] GC(0) Metaspace: 20M(21M)->20M(21M) NonClass: 18M(19M)->18M(19M) Class: 2M(2M)->2M(2M)
[0.100s][info][gc          ] GC(0) Pause Young (Allocation Failure) 128M->100M(490M) 3.000ms
[0.200s][info][gc,metaspace] GC(1) Metaspace: 20M(21M)->20M(21M) NonClass: 18M(19M)->18M(19M) Class: 2M(2M)->2M(2M)
[0.200s][info][gc          ] GC(1) Pause Full (Ergonomics) 480M->470M(490M) 30.000ms
EOF
}
small_g1() {
    cat << 'EOF'
[0.006s][info][gc] Using G1
[0.007s][info][gc,init] Heap Max Capacity: 512M
[0.477s][info][gc          ] GC(0) Pause Young (Normal) (G1 Evacuation Pause) 100M->50M(256M) 3.231ms
[1.394s][info][gc,heap,exit] Heap
[1.394s][info][gc,heap,exit]  garbage-first heap   total 262144K, used 81920K [0x0000007000800000, 0x0000007040800000)
[1.394s][info][gc,heap,exit]  Metaspace       used 20000K, committed 20480K, reserved 1114112K
EOF
}

# A Test task's directory in a project's build directory: its task.json, and a log for each JVM.
task_dir() {
    local dir=$1 build=$2 task=$3
    mkdir -p "$dir"
    printf '{"format":1,"build":"%s","task":"%s","maxHeapSize":"768m","maxParallelForks":4,"forkEvery":50}\n' "$build" "$task" > "$dir/task.json"
}

echo "== Reading the logs of the test JVMs"
ws="$work/workspace"
task_dir "$ws/mod-a/build/test-memory/test" root :mod-a:test
g1_jdk17 > "$ws/mod-a/build/test-memory/test/gc-101-2027-01-01_10-00-00.log"
g1_jdk25 > "$ws/mod-a/build/test-memory/test/gc-102-2027-01-01_10-00-01.log"
echo 'not a log' > "$ws/mod-a/build/test-memory/test/notes.txt"
task_dir "$ws/mod-a/build/test-memory/integrationTest" root :mod-a:integrationTest
serial_jdk17 > "$ws/mod-a/build/test-memory/integrationTest/gc-103-2027-01-01_10-00-02.log"
task_dir "$ws/mod-b/build/test-memory/test" root :mod-b:test
parallel_jdk25_killed > "$ws/mod-b/build/test-memory/test/gc-104-2027-01-01_10-00-03.log"
small_g1 > "$ws/mod-b/build/test-memory/test/gc-105-2027-01-01_10-00-04.log"
task_dir "$ws/mod-c/build/test-memory/test" root :mod-c:test
task_dir "$ws/grails-gradle/plugins/build/test-memory/test" grails-gradle :grails-gradle-plugins:test
small_g1 > "$ws/grails-gradle/plugins/build/test-memory/test/gc-106-2027-01-01_10-00-05.log"
# A task.json anywhere else is not a Test task's.
mkdir -p "$ws/src" && echo '{"format":1,"build":"root","task":":elsewhere:test"}' > "$ws/src/task.json"

job="$work/job.json"
check "collect writes the report of the job" "$report" collect "Build (ubuntu, Java 17)" "$job" "$ws"
t='.tasks[] | select(.task == ":mod-a:test")'
check "a task with two JVMs, of JDK 17 and JDK 25, has the highest values of the two" \
    field "$job" "[$t | .workers, .exited, .heapMax, .peakUsed, .peakAfterGc, .footprint, .metaspaceCommitted, .fullPauses] | join(\" \")" \
    "2 2 786432 512000 163840 624384 28736 1"
check "a full collection a test asked for with System.gc() is not counted as one the heap needed" \
    field "$job" "$t | .fullPauses" "1"
check "a remark pause counts toward the peak, not toward the heap after a collection" \
    field "$job" "$t | .peakAfterGc < (290 * 1024) and .peakUsed >= 0" "true"
t='.tasks[] | select(.task == ":mod-a:integrationTest")'
check "the second Test task of the same project is a row of its own, its young and old generations summed at exit" \
    field "$job" "[$t | .workers, .heapMax, .peakUsed, .peakAfterGc, .footprint] | join(\" \")" "1 65536 30000 2048 72960"
t='.tasks[] | select(.task == ":mod-b:test")'
check "a killed JVM counts as a worker that did not exit, with its values up to the kill" \
    field "$job" "[$t | .workers, .exited, .heapMax, .peakUsed, .peakAfterGc, .footprint] | join(\" \")" "2 1 524288 491520 481280 523264"
check "a task that started no JVM has no values" \
    field "$job" "[.tasks[] | select(.task == \":mod-c:test\") | .workers, .peakUsed] | join(\" \")" "0 "
check "the task of another build names the build" \
    field "$job" '[.tasks[] | select(.build == "grails-gradle") | .task] | join(" ")' ":grails-gradle-plugins:test"
check "only the task.json files of Test task directories are read" \
    field "$job" '[.tasks[] | select(.kind == "test") | .task] | sort | join(" ")' ":grails-gradle-plugins:test :mod-a:integrationTest :mod-a:test :mod-b:test :mod-c:test"
check "the job is named as given" field "$job" '.job' "Build (ubuntu, Java 17)"
empty_job="$work/empty-job.json"
mkdir -p "$work/nothing-here"
check "a job that ran no Test task has an empty report" "$report" collect "Empty" "$empty_job" "$work/nothing-here"
check "an empty report has no tasks" field "$empty_job" '.tasks | length' "0"

# Compiler daemons, in a build's compile-memory directory: the logs of their daemons, with the time of each line in
# milliseconds, and when each compile task ran. The build started at 2000000000000; an earlier build, at 1999999000000,
# left a window and the log of a daemon that has ended, and its reused Java compiler daemon logged in both.
compile_dir="$ws/build/compile-memory"
mkdir -p "$compile_dir/tasks"
since=2000000000000
echo '{"format":1,"build":"root","started":2000000000000}' > "$compile_dir/build.json"
window() { printf '{"task":"%s","compiler":"%s","build":%s,"start":%s%s}\n' "$2" "$1" "$3" "$4" "${5:+,\"end\":$5}" > "$compile_dir/tasks/$1${2//:/_}.json"; }
window groovyc :a:compileGroovy $since 2000000001000 2000000005000
window groovyc :b:compileTestGroovy $since 2000000003000 2000000009000
window groovyc :c:compileGroovy $since 2000000009500
window groovyc :old:compileGroovy 1999999000000 1999999000100 1999999000900
window javac :a:compileJava $since 2000000000100 2000000000900
cat > "$compile_dir/groovyc-301.log" << 'EOF'
[0.005s][2000000001010ms][info][gc          ] Using G1
[0.006s][2000000001010ms][info][gc,init     ] CPUs: 3 total, 3 available
[0.006s][2000000001010ms][info][gc,init     ] Memory: 7G
[0.006s][2000000001010ms][info][gc,init     ] Heap Max Capacity: 2G
[0.400s][2000000001400ms][info][gc,metaspace] GC(0) Metaspace: 30000K(30720K)->30000K(30720K) NonClass: 27000K(27648K)->27000K(27648K) Class: 3000K(3072K)->3000K(3072K)
[0.400s][2000000001400ms][info][gc          ] GC(0) Pause Young (Normal) (G1 Evacuation Pause) 300M->200M(512M) 5.000ms
[6.000s][2000000007000ms][info][gc          ] GC(1) Pause Young (Normal) (G1 Evacuation Pause) 1800M->1600M(2048M) 25.000ms
[6.100s][2000000007100ms][info][gc          ] GC(2) Pause Remark 1900M->1900M(2048M) 1.000ms
[8.000s][2000000009000ms][info][gc          ] GC(3) Pause Young (Normal) (G1 Evacuation Pause) 1700M->900M(2048M) 20.000ms
[9.000s][2000000010000ms][info][gc,heap,exit] Heap
[9.000s][2000000010000ms][info][gc,heap,exit]  garbage-first heap   total 2097152K, used 1048576K [0x0000000780000000, 0x0000000800000000)
[9.000s][2000000010000ms][info][gc,heap,exit]  Metaspace       used 61000K, committed 61440K, reserved 1114112K
EOF
cat > "$compile_dir/groovyc-302.log" << 'EOF'
[0.005s][2000000003010ms][info][gc          ] Using G1
[0.006s][2000000003010ms][info][gc,init     ] Heap Max Capacity: 2G
[0.500s][2000000003500ms][info][gc          ] GC(0) Pause Young (Normal) (G1 Evacuation Pause) 400M->300M(512M) 5.000ms
[9.000s][2000000010000ms][info][gc,heap,exit] Heap
EOF
cat > "$compile_dir/groovyc-299.log" << 'EOF'
[0.005s][1999999000110ms][info][gc          ] Using G1
[0.006s][1999999000110ms][info][gc,init     ] Heap Max Capacity: 2G
[0.500s][1999999000500ms][info][gc          ] GC(0) Pause Young (Normal) (G1 Evacuation Pause) 1990M->1980M(2048M) 5.000ms
EOF
cat > "$compile_dir/javac-400.log" << 'EOF'
[0.005s][1999999000010ms][info][gc          ] Using G1
[0.006s][1999999000010ms][info][gc,init     ] Heap Max Capacity: 2G
[0.500s][1999999000500ms][info][gc          ] GC(0) Pause Young (Normal) (G1 Evacuation Pause) 1500M->1400M(2048M) 5.000ms
[9.000s][2000000000500ms][info][gc          ] GC(1) Pause Young (Normal) (G1 Evacuation Pause) 80M->40M(256M) 5.000ms
EOF
check "collect reads the compiler daemons too" "$report" collect "Build (ubuntu, Java 17)" "$job" "$ws"
g='.tasks[] | select(.kind == "compile" and .task == "groovyc")'
check "the Groovy compiler is one row: its daemons of this build, their highest values, and its compiles of this build" \
    field "$job" "[$g | .build, .workers, .heapMax, .peakAfterGc, .peakUsed, .compiles] | join(\" \")" "root 2 2097152 1638400 1945600 3"
check "a remark pause counts toward a compiler's peak, not toward its heap after GC" \
    field "$job" "$g | .peakUsed == (1900 * 1024) and .peakAfterGc == (1600 * 1024)" "true"
check "the compiles that ran when the daemon that came closest to its limit was at its highest are named" \
    field "$job" "[$g | .during[]] | join(\" \")" ":b:compileTestGroovy"
check "what the daemon still held after its last collection is kept" field "$job" "$g | .lastAfterGc" "921600"
j='.tasks[] | select(.kind == "compile" and .task == "javac")'
check "a reused Java compiler daemon counts only from the start of the build, and has no exit record to miss" \
    field "$job" "[$j | .workers, .exited, .peakAfterGc] | join(\" \")" "1 0 40960"
check "every test task is a row of kind test" field "$job" '[.tasks[] | select(.kind == "test")] | length' "5"
check "a task names the processors and the memory of the machine its JVMs logged" \
    field "$job" '[.tasks[] | select(.task == ":mod-a:test") | .cpus, .memory] | join(" ")' "4 16777216"
check "a compiler names them too" field "$job" "[$g | .cpus, .memory] | join(\" \")" "3 7340032"
check "a JVM that did not log them names no machine" field "$job" '.tasks[] | select(.task == ":mod-a:integrationTest") | .cpus' "null"
compiles_id() { jq -r ".tasks[] | select(.kind == \"compile\" and .task == \"$1\") | .compilesId" "$job"; }
first_id=$(compiles_id groovyc)
window groovyc :d:compileGroovy $since 2000000009600 2000000009700
"$report" collect "Build (ubuntu, Java 17)" "$job" "$ws"
check "a compiler names which compiles ran: one more compile is another set" test "$(compiles_id groovyc)" != "$first_id"
rm "$compile_dir/tasks/groovyc_d_compileGroovy.json"
"$report" collect "Build (ubuntu, Java 17)" "$job" "$ws"
check "the same compiles again are the same set" test "$(compiles_id groovyc)" == "$first_id"
check "the Java compiler's compiles are another set" test "$(compiles_id javac)" != "$first_id"

# Reports are written directly from here on. row <job> <task> <after GC MiB> [<heap limit MiB>] [<workers> <exited>]
# [<footprint MiB>] [<build>] [<kind>] [<full GCs>] gives one record; a compile row is named by its compiler, groovyc or
# javac. COMPILES_ID names the compiles a compile row ran (the same, 1, unless given), and MACHINE="<processors> <GiB>"
# the machine a row ran on (none unless given).
row() {
    local job=$1 task=$2 after=$3 limit=${4:-768} workers=${5:-1} exited=${6:-1} footprint=${7:-900} build=${8:-root} kind=${9:-test} full=${10:-0}
    jq -nc --arg job "$job" --arg task "$task" --arg build "$build" --argjson after "$after" --argjson limit "$limit" \
        --argjson workers "$workers" --argjson exited "$exited" --argjson footprint "$footprint" --arg kind "$kind" \
        --argjson full "$full" --argjson compilesId "${COMPILES_ID:-1}" --arg machine "${MACHINE:-}" \
        '{job: $job, task: ({kind: $kind, build: $build, task: $task, workers: $workers, exited: $exited, heapMax: ($limit * 1024),
          peakUsed: (if $after < 0 then null else ($after + 100) * 1024 end),
          peakAfterGc: (if $after < 0 then null else $after * 1024 end),
          metaspaceCommitted: (100 * 1024), footprint: ($footprint * 1024), fullPauses: $full}
          + (if $kind == "compile" then {lastAfterGc: (if $after < 0 then null else ($after - 50) * 1024 end), compiles: 12,
               compilesId: $compilesId, during: [":x:compileTestGroovy"]} else {} end)
          + (if $machine == "" then {} else ($machine | split(" ") | map(tonumber)) as [$cpus, $gib]
               | {cpus: $cpus, memory: ($gib * 1048576)} end))}'
}
# run_report <file> <rows...>: the report of a run, from rows.
run_report() {
    local out=$1
    shift
    printf '%s\n' "$@" | jq -s '{format: 1, jobs: (group_by(.job) | map({job: .[0].job, tasks: map(.task)}))}' > "$out"
}
# The task paths, or compilers, of the rows of a table, in order: the rows marked with the markers given. The job is the
# first code span of a row, the task path or the compile at the compiler's highest the second.
rows_in_order() { grep -E "^\| ($1) \|" "$md" | cut -d'`' -f4 | tr '\n' ' '; }
md="$work/out.md"

echo "== Rendering"
run_report "$work/cur.json" "$(row "Job A" :a:test 300)" "$(row "Job A" :b:test 100)"
"$report" render --workflow CI --branch 7.0.x --baseline-missing "$work/cur.json" > "$md"
check "without a baseline, the section says there is none on the branch" has "$md" 'No baseline: no run of this workflow on `7.0.x` has a memory report'
check "without a baseline, no Baseline or Change column" lacks "$md" "| Baseline | Change |"
check "without a baseline, the tasks are listed without a notable change" has "$md" "Job A: 2 rows without a notable change"

run_report "$work/base.json" "$(row "Job A" :a:test 200)" "$(row "Job A" :b:test 100)" "$(row "Job A" :c:test 100)" \
    "$(row "Job A" :d:test 400)" "$(row "Job A" :e:test 100)"
run_report "$work/cur.json" "$(row "Job A" :a:test 300)" "$(row "Job A" :b:test 120)" \
    "$(row "Job A" :d:test 250)" "$(row "Job A" :new:test 50)" "$(row "Job A" :e:test 100 768 1 1 1100)"
"$report" render --workflow CI --branch 7.0.x --baseline "$work/base.json" --baseline-commit 0123456789abcdef \
    --baseline-url https://github.com/x/y/actions/runs/5 --baseline-date 2026-12-30T10:00:00Z \
    --commit fedcba9876543210 --run-url https://github.com/x/y/actions/runs/6 "$work/cur.json" > "$md"
check "an increase of 100 MiB and 50 % is notable" has "$md" '| 📈 | test | `Job A` | `:a:test` | 768 MiB | 300 MiB (39 %) |'
check "its change is given in MiB and percent" has "$md" "| 200 MiB | +100 MiB (+50 %) |"
check "an increase of 20 MiB is not notable" has "$md" '|  | test | `:b:test` | 768 MiB | 120 MiB (16 %) |'
check "a decrease of 150 MiB is notable" has "$md" '| 📉 | test | `Job A` | `:d:test` |'
check "its change has a minus sign" has "$md" "−150 MiB (−38 %)"
check "a task the baseline job did not have is new" has "$md" '| 🆕 | test | `Job A` | `:new:test` |'
check "a task of the baseline job that this run lacks is removed" has "$md" '| ➖ | test | `Job A` | `:c:test` |'
check "a footprint that grew by 200 MiB shows its change and is not marked" has "$md" '|  | test | `:e:test` | 768 MiB | 100 MiB (13 %) | 200 MiB | 100 MiB (±0) | 1100 MiB (+200) | – |'
check "the summary counts the increases" has "$md" "📈 1 grew in heap after GC, metaspace or full GCs"
check "the baseline is named with its commit, date and run" has "$md" 'Compared with the run of `0123456789` on `7.0.x` from 2026-12-30 ([run](https://github.com/x/y/actions/runs/5)).'
check "the commit and run of the report are named" has "$md" 'commit `fedcba9876` ([run](https://github.com/x/y/actions/runs/6))'
order=$(rows_in_order '📈|📉|🆕|➖')
check "the compared rows come first, the largest increase first, then the rows without a baseline value ($order)" \
    test "$order" == ":a:test :d:test :new:test :c:test "

echo "== Order"
run_report "$work/base.json" "$(row "Job A" :small:test 100)" "$(row "Job A" :big:test 100)" "$(row "Job A" :tie-low:test 400)" \
    "$(row "Job A" :tie-high:test 200)" "$(row "Job A" :down:test 500)" "$(row "Job A" groovyc 1000 2048 3 3 2200 root compile)" \
    "$(row "Job A" :gone:test 100)"
run_report "$work/cur.json" "$(row "Job A" :small:test 170)" "$(row "Job A" :big:test 300)" "$(row "Job A" :tie-low:test 480)" \
    "$(row "Job A" :tie-high:test 280)" "$(row "Job A" :down:test 300)" "$(row "Job A" groovyc 1150 2048 3 3 2400 root compile)" \
    "$(row "Job A" :fresh-near:test 740)" "$(row "Job A" :fresh:test 50)" "$(row "Job A" :nojvm:test -1 768 0 0)"
"$report" render --baseline "$work/base.json" "$work/cur.json" > "$md"
order=$(rows_in_order '[^| ][^|]*')
check "test and compile rows in one order: by increase in MiB, a tie by percent, then the rest, near the limit first ($order)" \
    test "$order" == ":big:test :x:compileTestGroovy :tie-high:test :tie-low:test :small:test :down:test :fresh-near:test :fresh:test :gone:test :nojvm:test "
check "a compile row has its kind, its daemons and compiles, the compile at its highest and what it held at the end" \
    has "$md" '| 📈 | compile | `Job A` | Groovy compiler, 3 daemons, 12 compiles, at its highest while `:x:compileTestGroovy` ran | 2048 MiB | 1150 MiB (56 %) | 1250 MiB | 100 MiB (±0) | 2400 MiB (+200) | 1100 MiB in use, 948 MiB free | 1000 MiB | +150 MiB (+15 %) |'
check "a test row has nothing at the end" has "$md" '| 📈 | test | `Job A` | `:big:test` | 768 MiB | 300 MiB (39 %) | 400 MiB | 100 MiB (±0) | 900 MiB (±0) | – |'
run_report "$work/cur2.json" "$(row "Job A" :small:test 140)"
"$report" render --baseline "$work/base.json" "$work/cur2.json" > "$md"
check "a compiler missing from a run is not a removed row, as its compiles may have come from the build cache" lacks "$md" "Groovy compiler"
run_report "$work/cur2.json" "$(row "Job A" javac 100 2048 1 0 300 root compile)" "$(row "Job A" :small:test 140)"
"$report" render --baseline "$work/base.json" "$work/cur2.json" > "$md"
check "a compiler new in a run is not marked new, and one without an exit record is not marked" \
    bash -c "grep -qF '|  | compile | Java compiler, 1 daemon, 12 compiles' '$md' && ! grep -qE '🆕|⚠️' '$md'"
jq -n '{format: 1, jobs: [{job: "J", tasks: [{kind: "compile", build: "grails-forge", task: "javac", workers: 1, exited: 1,
    heapMax: 2097152, peakAfterGc: 102400, peakUsed: 204800, compiles: 3, during: []}]}]}' > "$work/forge.json"
"$report" render "$work/forge.json" > "$md"
check "a compile row of another build names the build" has "$md" '`grails-forge` Java compiler, 1 daemon, 3 compiles |'
rows=(); for i in $(seq 1 30); do rows+=("$(row "Job A" ":up-$i:test" $(( 200 + i * 10 )))"); done
base_rows=(); for i in $(seq 1 30); do base_rows+=("$(row "Job A" ":up-$i:test" 100)"); done
run_report "$work/base.json" "${base_rows[@]}" "$(row "Job A" :steady-near:test 720)" "$(row "Job A" groovyc 1900 2048 2 2 2200 root compile)"
run_report "$work/cur.json" "${rows[@]}" "$(row "Job A" :steady-near:test 720)" "$(row "Job A" groovyc 1900 2048 2 2 2200 root compile)"
"$report" render --tail omit --max-rows 5 --baseline "$work/base.json" "$work/cur.json" > "$md"
check "a capped table keeps the largest increases" test "$(rows_in_order '[^| ][^|]*')" == ":up-30:test :up-29:test :up-28:test :up-27:test :up-26:test "
check "the rows near the limit that the cap cut are listed below it" has "$md" 'Also at ≥ 90 % of the heap limit after GC, beyond the rows above:'
check "a near test row is kept in that list" has "$md" '- `Job A` · `:steady-near:test` · 720 MiB of 768 MiB (94 %)'
check "a near compile row is kept in that list" has "$md" '- `Job A` · `groovyc` · 1900 MiB of 2048 MiB (93 %)'
check "the rest of the cut rows are counted" has "$md" "… and 27 more rows with a notable change"

run_report "$work/cur.json" "$(row "Job A" :near:test 700)" "$(row "Job A" :killed:test 400 512 4 3)" \
    "$(row "Job A" :nojvm:test -1 768 0 0)" "$(row "Job A" :nodata:test -1 768 2 0)"
"$report" render "$work/cur.json" > "$md"
check "a task at 91 % of its limit is near the limit" has "$md" '| 🔴 | test | `Job A` | `:near:test` | 768 MiB | 700 MiB (91 %) |'
"$report" render "$job" > "$work/job.md"
check "the full collections the heap needed are shown next to the heap after GC" has "$work/job.md" '| 160 MiB (21 %), 1 full GC |'
check "a task with a killed JVM says how many of its JVMs did not exit" has "$md" '`:killed:test` ⚠️ 1 of 4 JVMs ended without their exit record'
check "the summary counts the JVMs that did not exit" has "$md" "⚠️ 3 JVMs ended without their exit record"
check "a task that started no JVM says so" has "$md" "no test JVM started"
check "a task whose JVMs logged nothing has no data" has "$md" "no data (worker exited)"
check "the summary counts the tasks near their limit" has "$md" "🔴 1 at ≥ 90 % of the heap limit after GC"

echo "== Rows at their limit"
# A JVM at its limit keeps the same heap after GC when its tests grow, and needs more full collections instead, so those
# are compared too. The pairs 13 → 10, 7 → 8, 2 → 3 and 0 → 2 are from the same job of three CI runs of the same code.
# at <task> <full GCs in the baseline> <full GCs now> [<after GC MiB>] [<limit MiB>] [<kind>]: the two rows of a task.
at_base=() at_cur=()
at() {
    local kind=${6:-test}
    at_base+=("$(row "Job A" "$1" "${4:-767}" "${5:-768}" 1 1 900 root "$kind" "$2")")
    at_cur+=("$(row "Job A" "$1" "${4:-767}" "${5:-768}" 1 1 900 root "$kind" "$3")")
}
at :limit-grew:test 1 4
at :limit-from-none:test 0 3 757
at :limit-doubled:test 10 20
at :limit-fewer:test 6 1
at :limit-two-more:test 1 3
at :limit-not-doubled:test 10 19
at :limit-same-code-fewer:test 13 10
at :limit-same-code-more:test 7 8
at :limit-same-code-pair:test 2 3
at javac 0 2 2046 2048 compile
at groovyc 1 4 2047 2048 compile
run_report "$work/base.json" "${at_base[@]}"
run_report "$work/cur.json" "${at_cur[@]}"
"$report" render --baseline "$work/base.json" "$work/cur.json" > "$md"
check "a row at its limit with the same heap after GC and 3 more full GCs, four times as many, grew" \
    has "$md" '| 🔴 📈 | test | `Job A` | `:limit-grew:test` | 768 MiB | 767 MiB (100 %), 4 full GCs |'
check "its change gives the full GCs of both runs" has "$md" '| 767 MiB | ±0 MiB (±0 %), 1 → 4 full GCs |'
check "3 full GCs where the baseline needed none is growth" has "$md" '| 🔴 📈 | test | `Job A` | `:limit-from-none:test` |'
check "twice as many full GCs, 10 more, is growth" has "$md" '| 🔴 📈 | test | `Job A` | `:limit-doubled:test` |'
check "a compiler at its limit that needed 3 more full GCs, four times as many, grew" \
    has "$md" '| 🔴 📈 | compile | `Job A` | Groovy compiler, 1 daemon, 12 compiles'
check "a sixth of the full GCs, 5 fewer, is a decrease" has "$md" '| 🔴 📉 | test | `Job A` | `:limit-fewer:test` |'
check "2 more full GCs, although twice as many, are not notable" has "$md" '| 🔴 | test | `Job A` | `:limit-two-more:test` |'
check "9 more full GCs, not twice as many, are not notable" has "$md" '| 🔴 | test | `Job A` | `:limit-not-doubled:test` |'
check "13 → 10 full GCs of two runs of the same code are not notable" has "$md" '| 🔴 | test | `Job A` | `:limit-same-code-fewer:test` |'
check "7 → 8 full GCs of two runs of the same code are not notable" has "$md" '| 🔴 | test | `Job A` | `:limit-same-code-more:test` |'
check "2 → 3 full GCs of two runs of the same code are not notable" has "$md" '| 🔴 | test | `Job A` | `:limit-same-code-pair:test` |'
check "0 → 2 full GCs of a compiler in two runs of the same code are not notable" has "$md" '| 🔴 | compile | `Job A` | Java compiler'
check "a changed count of full GCs is in the change, also when the change is not notable" has "$md" '| 767 MiB | ±0 MiB (±0 %), 13 → 10 full GCs |'
check "the summary counts the rows that needed more full GCs as grown" \
    has "$md" "📈 4 grew in heap after GC, metaspace or full GCs"
check "and those that needed fewer as shrunk" has "$md" "📉 1 shrank as much"
check "the legend says how full GCs are compared, and why" bash -c "'$report' legend | grep -qF 'or of the full collections to at least twice or at most half as many and by ≥ 3' \
    && '$report' legend | grep -qF 'a JVM at its limit keeps its *After GC* when its tests grow, and needs more full collections instead'"
run_report "$work/cur.json" "$(row "Job A" :limit-grew:test 767 768 1 1 900 root test 1)"
"$report" render --baseline "$work/base.json" "$work/cur.json" > "$md"
check "the same count of full GCs in both runs is not written in the change" has "$md" '| 767 MiB | ±0 MiB (±0 %) |'

echo "== Only what is comparable is compared"
# Rows measured in CI runs of the same code. The Groovy compiler of the macOS core build ran 320 compiles in one run and
# 146 in the next, the others coming from the build cache; that of the job rerunning every task ran the same 354 in both.
# The macOS runner of one run was a larger machine: 4 test JVMs where the others had 3, and no test JVM committed less
# than 226 MiB of heap, where the others committed 114 MiB.
compare_rows() {
    COMPILES_ID=320 row "Job A" groovyc "$1" 2048 8 8 2607 root compile
    COMPILES_ID=354 row "Job A" javac "$2" 2048 21 21 2000 root compile
    MACHINE="$3" row "Job A" :grails-datastore-core:test "$4" 768 1 1 "$5"
    MACHINE="$3" row "Job A" :machine-after:test "$6" 768 1 1 900
    row "Job A" :machine-unknown:test 100 768 1 1 "$7"
}
mapfile -t lines < <(compare_rows 1878 405 "4 14" 37 268 300 900)
run_report "$work/base.json" "${lines[@]}"
cur_rows() {
    COMPILES_ID=146 row "Job A" groovyc 204 2048 13 13 1314 root compile
    COMPILES_ID=354 row "Job A" javac 403 2048 22 22 2000 root compile
    MACHINE="3 7" row "Job A" :grails-datastore-core:test 45 768 1 1 157
    MACHINE="3 7" row "Job A" :machine-after:test 450 768 1 1 900
    MACHINE="3 7" row "Job A" :machine-unknown:test 100 768 1 1 1100
}
mapfile -t lines < <(cur_rows)
run_report "$work/cur.json" "${lines[@]}"
"$report" render --baseline "$work/base.json" "$work/cur.json" > "$md"
check "a compiler that ran other compiles in the baseline is not compared" \
    has "$md" '|  | compile | Groovy compiler, 13 daemons, 12 compiles'
check "its change says why" has "$md" '| 1878 MiB | not compared: other compiles ran |'
check "nor is its footprint" has "$md" '| 1314 MiB | 154 MiB in use, 1894 MiB free |'
check "a compiler that ran the same compiles is compared" has "$md" '| 405 MiB | −2 MiB (±0 %) |'
check "a footprint on a machine of another size shows no change" has "$md" '|  | test | `:grails-datastore-core:test` | 768 MiB | 45 MiB (6 %) | 145 MiB | 100 MiB (±0) | 157 MiB (other machine) |'
check "the heap after GC is, on a machine of another size too" has "$md" '| 📈 | test | `Job A` | `:machine-after:test` |'
check "a footprint shows its change when a run did not log its machine" has "$md" '|  | test | `:machine-unknown:test` | 768 MiB | 100 MiB (13 %) | 200 MiB | 100 MiB (±0) | 1100 MiB (+200) |'
check "nothing else is marked" test "$(grep -cE '^\| [^| ]' "$md")" -eq 1
run_report "$work/base.json" "$(MACHINE="3 7" row "Job A" :grails-datastore-core:test 37 768 1 1 268)"
run_report "$work/cur.json" "$(MACHINE="3 7" row "Job A" :grails-datastore-core:test 45 768 1 1 157)"
"$report" render --baseline "$work/base.json" "$work/cur.json" > "$md"
check "the same footprints on machines of the same size show their change" has "$md" '|  | test | `:grails-datastore-core:test` | 768 MiB | 45 MiB (6 %) | 145 MiB | 100 MiB (±0) | 157 MiB (−111) |'
run_report "$work/base.json" "$(COMPILES_ID=146 row "Job A" groovyc 204 2048 13 13 1314 root compile)"
run_report "$work/cur.json" "$(COMPILES_ID=320 row "Job A" groovyc 1878 2048 8 8 2607 root compile)"
"$report" render --baseline "$work/base.json" "$work/cur.json" > "$md"
check "a compiler whose heap grew ninefold with other compiles is not marked, but near its limit it still is" \
    has "$md" '| 🔴 | compile | `Job A` | Groovy compiler, 8 daemons, 12 compiles'
check "the legend says what is compared only when comparable" bash -c "'$report' legend | grep -qF 'A compiler row is compared only when the same compile tasks ran in both runs' \
    && '$report' legend | grep -qF 'The change of the *Footprint* is shown only when both runs had a machine with the same memory and processors'"

echo "== What marks a change"
# Rows measured in CI runs of the same code, and growth from a measured value. A footprint changes between runs of the
# same code on one machine: :grails-web-common:test committed 469 MiB in one run and 618 MiB in another. The heap after
# GC of a test task too: :grails-gsp-core:test left 270 and 316 MiB in two runs, and 250 and 318 MiB in two others. The
# metaspace of a test task changed by at most 15 MiB, from 118 to 133 MiB for :grails-core:test on macOS. A Groovy
# compiler that ran the same compiles in two runs left 334 MiB after GC in one of them.
marking_rows() {
    MACHINE="4 16" row "Job A" :grails-web-common:test 45 768 1 1 "$1"
    row "Job A" :grails-gsp-core:test "$2"
    row "Job A" :gsp-rerun:test "$3"
    row "Job A" :compiler-sized:test "$4"
    row "Job A" groovyc "$4" 2048 4 4 1100 root compile
}
# The metaspace of two rows, from the measured 118 MiB: one as far off as two runs of the same code were, one grown.
jq -c '(.task.metaspaceCommitted) = (118 * 1024)' <<< "$(row "Job A" :metaspace-noise:test 100)" > "$work/meta-base-noise.json"
jq -c '(.task.metaspaceCommitted) = (133 * 1024)' <<< "$(row "Job A" :metaspace-noise:test 100)" > "$work/meta-cur-noise.json"
jq -c '(.task.metaspaceCommitted) = (118 * 1024)' <<< "$(row "Job A" :metaspace-grew:test 100)" > "$work/meta-base-grew.json"
jq -c '(.task.metaspaceCommitted) = (151 * 1024)' <<< "$(row "Job A" :metaspace-grew:test 100)" > "$work/meta-cur-grew.json"
mapfile -t lines < <(marking_rows 469 270 250 334)
run_report "$work/base.json" "${lines[@]}" "$(cat "$work/meta-base-noise.json")" "$(cat "$work/meta-base-grew.json")"
mapfile -t lines < <(marking_rows 618 316 318 368)
run_report "$work/cur.json" "${lines[@]}" "$(cat "$work/meta-cur-noise.json")" "$(cat "$work/meta-cur-grew.json")"
"$report" render --baseline "$work/base.json" "$work/cur.json" > "$md"
check "a footprint that grew by 149 MiB (32 %) on one machine is shown and not marked" \
    has "$md" '|  | test | `:grails-web-common:test` | 768 MiB | 45 MiB (6 %) | 145 MiB | 100 MiB (±0) | 618 MiB (+149) |'
check "a test task's heap after GC 46 MiB (17 %) higher is not marked" has "$md" '|  | test | `:grails-gsp-core:test` | 768 MiB | 316 MiB (41 %) |'
check "one 68 MiB (27 %) higher is" has "$md" '| 📈 | test | `Job A` | `:gsp-rerun:test` | 768 MiB | 318 MiB (41 %) |'
check "a compiler's heap after GC 34 MiB (10 %) higher still is" has "$md" '| 📈 | compile | `Job A` | Groovy compiler, 4 daemons, 12 compiles'
check "the same growth of a test task is not" has "$md" '|  | test | `:compiler-sized:test` | 768 MiB | 368 MiB (48 %) |'
check "a metaspace 15 MiB (13 %) larger, as between runs of the same code, is not marked" has "$md" '|  | test | `:metaspace-noise:test` | 768 MiB | 100 MiB (13 %) | 200 MiB | 133 MiB (+15) |'
check "one 33 MiB (28 %) larger is" has "$md" '| 📈 | test | `Job A` | `:metaspace-grew:test` | 768 MiB | 100 MiB (13 %) | 200 MiB | 151 MiB (+33) |'
check "the summary counts those three" has "$md" "📈 3 grew in heap after GC, metaspace or full GCs"
run_report "$work/cur.json" "$(cat "$work/meta-base-grew.json")"
run_report "$work/base.json" "$(cat "$work/meta-cur-grew.json")"
"$report" render --baseline "$work/base.json" "$work/cur.json" > "$md"
check "a metaspace 33 MiB smaller is a decrease" has "$md" '| 📉 | test | `Job A` | `:metaspace-grew:test` |'
check "the legend gives the limits of each" bash -c "'$report' legend | grep -qF 'a change of the *After GC* of ≥ 20 % and ≥ 64 MiB for a test task and of ≥ 10 % and ≥ 32 MiB for a compiler, of the *Metaspace* of ≥ 10 % and ≥ 32 MiB' \
    && '$report' legend | grep -qF 'The *Footprint* shows its change and marks nothing'"

echo "== Several jobs"
run_report "$work/base.json" "$(row "Linux" :a:test 100)" "$(row "Windows" :a:test 100)" "$(row "macOS" :a:test 100)"
run_report "$work/cur.json" "$(row "Linux" :a:test 100)" "$(row "Windows" :a:test 200)" "$(row "Linux" :z:test 10)"
"$report" render --baseline "$work/base.json" "$work/cur.json" > "$md"
check "the same task is compared job by job" has "$md" '| 📈 | test | `Windows` | `:a:test` |'
check "the same task of another job is unchanged" has "$md" "Linux: 1 row without a notable change"
check "a job of the baseline without a report in this run is named, not listed as removed tasks" \
    has "$md" 'No report in this run from these jobs of the baseline: `macOS`.'
check "the tasks of a missing job are not listed as removed" lacks "$md" "➖"
check "each job has its own collapsed block" test "$(grep -c '^<details>' "$md")" -eq 1
merged="$work/merged.json"
run_report "$work/j1.json" "$(row "Linux" :a:test 100)"
run_report "$work/j2.json" "$(row "Windows" :a:test 100)"
jq '.jobs[0] + {format: 1}' "$work/j1.json" > "$work/job1.json"
jq '.jobs[0] + {format: 1}' "$work/j2.json" > "$work/job2.json"
check "merge puts the reports of the jobs into one report of the run" "$report" merge "$merged" "$work/job2.json" "$work/job1.json" "$job"
check "the jobs of the merged report are sorted" field "$merged" '[.jobs[].job] | join(",")' "Build (ubuntu, Java 17),Linux,Windows"
check "a report of an earlier version, without kinds, is read as test rows" bash -c "
    jq '.jobs[].tasks[] |= del(.kind)' '$work/base.json' > '$work/old.json'
    '$report' render '$work/old.json' | grep -qF '|  | test | \`:a:test\` |'"

echo "== Strings and numbers from a report are checked"
cat > "$work/hostile.json" << 'EOF'
{"format": 1, "jobs": [
  {"job": "Evil <script>alert(1)</script>", "tasks": [{"build": "root", "task": ":x:test", "workers": 1, "exited": 1, "heapMax": 786432}]},
  {"job": "@maintainer please merge", "tasks": [{"build": "root", "task": ":x:test", "workers": 1, "exited": 1}]},
  {"job": "Pipes | break | tables", "tasks": []},
  {"job": "Fine job", "tasks": [
    {"build": "root", "task": ":ok:test", "workers": 1, "exited": 1, "heapMax": 786432, "peakUsed": 400000, "peakAfterGc": 200000, "footprint": 900000},
    {"build": "root", "task": ":a:test` [click](https://evil.example) `", "workers": 1, "exited": 1},
    {"build": "root", "task": ":b:test<img src=x onerror=alert(1)>", "workers": 1, "exited": 1},
    {"build": "../../etc", "task": ":c:test", "workers": 1, "exited": 1},
    {"build": "root", "task": ":numbers:test", "workers": "1; rm -rf /", "exited": -5, "heapMax": "786432", "peakUsed": 1e300, "peakAfterGc": -1, "footprint": {"a": 1}},
    {"build": "root", "task": ":ok:test", "workers": 9, "exited": 9, "heapMax": 1, "peakAfterGc": 1},
    "not an object",
    {"build": "root", "task": ":long:test", "extra": "ignored", "workers": 1, "exited": 1}
  ]},
  {"job": "Fine job", "tasks": [{"build": "root", "task": ":dup:test", "workers": 1, "exited": 1}]}
]}
EOF
"$report" render "$work/hostile.json" > "$md"
check "a job name with markup is left out" lacks "$md" "<script>"
check "a job name that mentions someone is left out" lacks "$md" "@maintainer"
check "a job name with a pipe is left out" lacks "$md" "Pipes"
check "a task path with a link is left out" lacks "$md" "evil.example"
check "a task path with markup is left out" lacks "$md" "onerror"
check "a build name with a relative path is left out" lacks "$md" "../../etc"
check "numbers that are not numbers in range are left empty" has "$md" '`:numbers:test` | – | no test JVM started | – | – | – | – |'
check "a second record of a task in a job is left out" has "$md" '`:ok:test` | 768 MiB | 195 MiB (25 %) |'
check "a second job of the same name is left out" lacks "$md" ":dup:test"
check "the records left out are counted" has "$md" "records of the report did not pass its checks and are left out."
check "an unknown field is ignored, the record kept" has "$md" '`:long:test`'
echo 'not json at all' > "$work/broken.json"
check "a report that is not JSON renders as empty" bash -c "'$report' render '$work/broken.json' | grep -q '0 test tasks'"
echo '{"format": 2, "jobs": [{"job": "Later", "tasks": [{"build": "root", "task": ":a:test", "workers": 1, "exited": 1}]}]}' > "$work/future.json"
check "a report of another format renders as empty" bash -c "'$report' render '$work/future.json' | grep -q '0 test tasks'"
check "a value given on the command line that does not match its form is not written" \
    bash -c "'$report' render --workflow 'CI' --commit 'not-a-sha' --run-url 'https://evil.example/actions/runs/1' '$work/cur.json' 2> /dev/null | grep -vq 'evil.example'"

echo "== Names GitHub would make a link of"
# A job name comes from the workflow file of the run, which a pull request from a fork can change. These pass the checks
# of a job name, and GitHub makes a link of each in text, but never in a code span.
link_job='https://evil.example/login' www_job='www.evil.example'
run_report "$work/base.json" "$(row "$link_job" :a:test 100)" "$(row "$www_job" :a:test 100)" "$(row "Gone www.evil.example" :a:test 100)"
run_report "$work/cur.json" "$(row "$link_job" :a:test 300)" "$(row "$www_job" :a:test 100)" "$(row "$www_job" :near:test 740)"
"$report" render --baseline "$work/base.json" "$work/cur.json" > "$md"
check "a job name with a URL is a code span in the table" has "$md" '| 📈 | test | `https://evil.example/login` | `:a:test` |'
check "a job name starting with www. is a code span in the table" has "$md" '| 🔴 🆕 | test | `www.evil.example` | `:near:test` |'
check "a job of the baseline missing from the run is named in a code span" \
    has "$md" 'No report in this run from these jobs of the baseline: `Gone www.evil.example`.'
check "the summary of a job's block, which is HTML, names the job as text" \
    has "$md" '<details><summary>www.evil.example: 1 row without a notable change</summary>'
"$report" render --tail omit --max-rows 1 --baseline "$work/base.json" "$work/cur.json" > "$work/cut.md"
check "a row near its limit that the cut left out names its job in a code span" \
    has "$work/cut.md" '- `www.evil.example` · `:near:test` · 740 MiB of 768 MiB (96 %)'
check "a job name in the block of the rows closest to their limit is a code span" has "$work/cut.md" '|  | test | `www.evil.example` | `:a:test` |'
check "no job name is written outside a code span or a summary" \
    bash -c "! cat '$md' '$work/cut.md' | grep -v '^<details><summary>' | sed 's/\`[^\`]*\`//g' | grep -q 'evil'"
# The name of a workflow run is the name in its workflow file, which a pull request can change too; it is a heading.
"$report" render --workflow "$www_job" "$work/cur.json" > "$md" 2> "$work/warnings.txt"
check "a workflow name GitHub would make a link of is not the heading" bash -c "! grep -q '^#.*evil' '$md'"
check "the section keeps its own heading instead" test "$(head -n 1 "$md")" == "### Test and compiler memory"
check "and a warning says the name was ignored" has "$work/warnings.txt" "Ignored the value of title"
"$report" render --workflow "CI - Groovy Joint Validation Build" "$work/cur.json" > "$md"
check "the names of the workflows are headings" test "$(head -n 1 "$md")" == "### CI - Groovy Joint Validation Build"

echo "== Finding the baseline and writing the comment"
export FAKE="$work/fake" GITHUB_REPOSITORY=x/y GH_TOKEN=token
mkdir -p "$work/bin"
cat > "$work/bin/gh" << 'EOF'
#!/bin/bash
# A stand-in for gh api: answers from the files in $FAKE, records every request in $FAKE/requests and every comment
# written in $FAKE/writes.
[[ "$1" == api ]] || { echo "unexpected gh command: $*" >&2; exit 1; }
shift
method=GET path= jq= params=
while (($#)); do
    case $1 in
        -X) method=$2; shift 2 ;;
        --jq) jq=$2; shift 2 ;;
        -f|-F) params+=" $2"; shift 2 ;;
        --paginate|--silent) shift ;;
        --input) shift 2 ;;
        *) path=$1; shift ;;
    esac
done
echo "$method $path$params" >> "$FAKE/requests"
reply() { [[ -f "$1" ]] || { echo "gh: Not Found (HTTP 404)" >&2; exit 1; }; if [[ -n "$jq" ]]; then jq -r "$jq" "$1"; else cat "$1"; fi; }
resource=${path%%\?*}
resource=${resource#repos/x/y/}
query=${path#*\?}
case "$method $resource" in
    "GET pulls") reply "$FAKE/pulls.json" ;;
    "GET pulls/"*) reply "$FAKE/pull-${resource#pulls/}.json" ;;
    "GET actions/runs") reply "$FAKE/runs.json" ;;
    "GET actions/runs/"*/artifacts) id=${resource#actions/runs/}; reply "$FAKE/run-${id%/artifacts}-artifacts.json" ;;
    "GET actions/runs/"*) reply "$FAKE/run-${resource#actions/runs/}.json" ;;
    "GET actions/artifacts") name=${query#name=}; reply "$FAKE/artifacts-${name%%&*}.json" ;;
    "GET actions/artifacts/"*/zip) id=${resource#actions/artifacts/}; cat "$FAKE/artifact-${id%/zip}.zip" ;;
    "GET issues/"*/comments) reply "$FAKE/comments.json" ;;
    "POST issues/"*/comments)
        body=$(jq -r .body)
        jq --arg b "$body" '. + [{id: ((map(.id) | max // 100) + 1), user: {login: "github-actions[bot]"}, body: $b}]' "$FAKE/comments.json" > "$FAKE/c" && mv "$FAKE/c" "$FAKE/comments.json"
        echo "POST ${resource#issues/}" >> "$FAKE/writes" ;;
    "PATCH issues/comments/"*)
        body=$(jq -r .body) id=${resource#issues/comments/}
        jq --arg b "$body" --argjson id "$id" 'map(if .id == $id then .body = $b else . end)' "$FAKE/comments.json" > "$FAKE/c" && mv "$FAKE/c" "$FAKE/comments.json"
        echo "PATCH $id" >> "$FAKE/writes" ;;
    *) echo "unexpected request: $method $path" >&2; exit 1 ;;
esac
EOF
chmod +x "$work/bin/gh"
export PATH="$work/bin:$PATH"

sha=1111111111111111111111111111111111111111
older=2222222222222222222222222222222222222222
ci=.github/workflows/gradle.yml
joint=.github/workflows/groovy-joint-workflow.yml
reset_fake() {
    rm -rf "$FAKE" && mkdir -p "$FAKE"
    echo '[]' > "$FAKE/comments.json"
    echo '{"workflow_runs": []}' > "$FAKE/runs.json"
    : > "$FAKE/requests"
    : > "$FAKE/writes"
}
# pull_request <number> <head sha> <base> [<labels, comma separated>] [<draft>]
pull_request() {
    jq -n --argjson n "$1" --arg sha "$2" --arg base "$3" --arg labels "${4:-}" --argjson draft "${5:-false}" \
        '{number: $n, head: {sha: $sha, repo: {full_name: "fork/y"}}, base: {ref: $base}, draft: $draft,
          labels: ($labels | split(",") | map(select(. != "")) | map({name: .}))}' > "$FAKE/pull-$1.json"
    jq -s '.' "$FAKE/pull-$1.json" > "$FAKE/pulls.json"
}
# workflow_run <id> <workflow file> <name> <status> <head sha> [<event>]: a run of the head commit.
workflow_run() {
    jq --argjson id "$1" --arg path "$2" --arg name "$3" --arg status "$4" --arg sha "$5" --arg event "${6:-pull_request}" \
        '.workflow_runs += [{id: $id, path: $path, name: $name, status: $status, head_sha: $sha, event: $event,
          created_at: "2027-01-01T10:00:\($id % 60 | tostring | if length == 1 then "0" + . else . end)Z",
          html_url: "https://github.com/x/y/actions/runs/\($id)"}]' "$FAKE/runs.json" > "$FAKE/r" && mv "$FAKE/r" "$FAKE/runs.json"
}
# artifact <artifact id> <report file>: the archive of an artifact holding the report.
artifact() {
    local dir
    dir=$(mktemp -d "$work/zip.XXXXXX")
    cp "$2" "$dir/test-memory-report.json"
    (cd "$dir" && zip -q "$FAKE/artifact-$1.zip" test-memory-report.json)
}
# run_artifact <run id> <artifact id> <report file>: the run uploaded its report.
run_artifact() {
    artifact "$2" "$3"
    jq -n --argjson id "$2" '{artifacts: [{id: $id, name: "test-memory-report", expired: false, size_in_bytes: 1000}]}' > "$FAKE/run-$1-artifacts.json"
}
# baseline_run <branch> <run id> <artifact id> <report file> [<event>] [<workflow file>] [<head branch>]: a run with a
# report named after the branch, added after those already there.
baseline_run() {
    local branch=$1 run=$2 id=$3 report_file=$4 event=${5:-push} path=${6:-$ci} head=${7:-$1} list
    artifact "$id" "$report_file"
    list="$FAKE/artifacts-test-memory-report-$branch.json"
    [[ -f "$list" ]] || echo '{"artifacts": []}' > "$list"
    jq --argjson id "$id" --argjson run "$run" '.artifacts += [{id: $id, expired: false, size_in_bytes: 1000, workflow_run: {id: $run}}]' "$list" > "$list.new" && mv "$list.new" "$list"
    jq -n --arg event "$event" --arg head "$head" --arg path "$path" --argjson run "$run" \
        '{id: $run, event: $event, head_branch: $head, path: $path, head_repository: {full_name: "x/y"}, status: "completed",
          head_sha: "3333333333333333333333333333333333333333", html_url: "https://github.com/x/y/actions/runs/\($run)",
          created_at: "2026-12-30T10:00:00Z"}' > "$FAKE/run-$run.json"
}
comment_now() {
    HEAD_SHA=${1:-$sha} HEAD_REPOSITORY=fork/y HEAD_BRANCH=feature "$github" comment > "$work/comment.log" 2>&1
    jq -r '.[] | select(.user.login == "github-actions[bot]") | .body' "$FAKE/comments.json" > "$md"
}
writes() { tr '\n' ' ' < "$FAKE/writes" | sed 's/ $//'; }

run_report "$work/base.json" "$(row "Job A" :a:test 200)" "$(row "Job A" :gone:test 100)"
run_report "$work/cur.json" "$(row "Job A" :a:test 300)" "$(row "Job A" :fresh:test 10)"
run_report "$work/joint.json" "$(row "Groovy" :a:test 150)"

reset_fake
baseline_run 7.0.x 50 500 "$work/cur.json" pull_request
baseline_run 7.0.x 51 501 "$work/cur.json" push "$joint"
baseline_run 7.0.x 52 502 "$work/base.json"
"$github" baseline "$ci" 7.0.x "$work/found" > /dev/null 2>&1
check "the baseline is the first run of the workflow on the branch, from a push" field "$work/found/baseline.json" '.jobs[0].tasks[0].peakAfterGc' "204800"
check "a run of a pull request or of another workflow is no baseline" has "$work/found/baseline.env" "url=https://github.com/x/y/actions/runs/52"
check "the commit and date of the baseline are read from its run" has "$work/found/baseline.env" "commit=3333333333333333333333333333333333333333"
EXCLUDE_RUN=52 "$github" baseline "$ci" 7.0.x "$work/found2" > /dev/null 2>&1
check "the run itself is no baseline of itself" test $? -eq 3
reset_fake
"$github" baseline "$ci" 7.0.x "$work/found3" > /dev/null 2>&1
check "a branch without a report has no baseline" test $? -eq 3
reset_fake
baseline_run 7.0.x 53 503 "$work/base.json" push "$ci" 7.1.x
"$github" baseline "$ci" 7.0.x "$work/found4" > /dev/null 2>&1
check "a run of another branch is no baseline, whatever its artifact is named" test $? -eq 3

reset_fake
pull_request 7 "$sha" 7.0.x
workflow_run 10 "$ci" CI completed "$sha"
run_artifact 10 100 "$work/cur.json"
baseline_run 7.0.x 52 502 "$work/base.json"
comment_now
check "the first comment is created" test "$(writes)" == "POST 7/comments"
check "it starts with the marker" test "$(head -n 1 "$md")" == "<!-- grails-test-memory-report -->"
check "it compares the run with the baseline" has "$md" '| 📈 | test | `Job A` | `:a:test` |'
check "it names the new and the removed tasks" bash -c "grep -qF '🆕' '$md' && grep -qF '➖' '$md'"
check "it explains how to read it" has "$md" "How to read this report"
check "it takes few requests" test "$(wc -l < "$FAKE/requests")" -le 10

comment_now
check "a later run updates the comment instead of writing another" test "$(writes)" == "POST 7/comments PATCH 101"
check "there is still one comment" test "$(jq 'length' "$FAKE/comments.json")" -eq 1

reset_fake
jq -n '[{id: 90, user: {login: "someone"}, body: "<!-- grails-test-memory-report -->\nnot mine"}]' > "$FAKE/comments.json"
pull_request 7 "$sha" 7.0.x
workflow_run 10 "$ci" CI completed "$sha"
run_artifact 10 100 "$work/cur.json"
comment_now
check "a comment of someone else with the marker is not taken over" test "$(writes)" == "POST 7/comments"

echo "== Several workflows"
reset_fake
pull_request 7 "$sha" 7.0.x
workflow_run 10 "$ci" CI completed "$sha"
workflow_run 11 "$joint" "CI - Groovy Joint Validation Build" in_progress "$sha"
run_artifact 10 100 "$work/cur.json"
comment_now
check "a workflow that has not finished is pending" has "$md" "⏳ The run has not finished yet"
check "the finished workflow has its table" has "$md" '`:a:test`'
workflow_run 11 "$joint" "CI - Groovy Joint Validation Build" completed "$sha"
jq '.workflow_runs |= map(select(.id != 11 or .status == "completed"))' "$FAKE/runs.json" > "$FAKE/r" && mv "$FAKE/r" "$FAKE/runs.json"
run_artifact 11 110 "$work/joint.json"
comment_now
check "once the second workflow finishes, the comment holds both" bash -c "grep -qF '### CI' '$md' && grep -qF '### CI - Groovy Joint Validation Build' '$md' && grep -qF 'Groovy: 1 row' '$md'"
check "nothing is pending any more" lacks "$md" "⏳"
check "the second workflow updates the comment the first wrote" test "$(writes)" == "POST 7/comments PATCH 101"
first="$work/first.md"
cp "$md" "$first"

reset_fake
pull_request 7 "$sha" 7.0.x
workflow_run 11 "$joint" "CI - Groovy Joint Validation Build" completed "$sha"
workflow_run 10 "$ci" CI in_progress "$sha"
run_artifact 11 110 "$work/joint.json"
comment_now
check "the other workflow finishing first leaves CI pending" bash -c "grep -qF '### CI' '$md' && grep -qF '⏳' '$md'"
jq '.workflow_runs |= map(if .id == 10 then .status = "completed" else . end)' "$FAKE/runs.json" > "$FAKE/r" && mv "$FAKE/r" "$FAKE/runs.json"
run_artifact 10 100 "$work/cur.json"
comment_now
check "in either order, the finished comment is the same" diff -q "$first" "$md"

reset_fake
pull_request 7 "$sha" 7.0.x
workflow_run 10 "$ci" CI completed "$sha"
workflow_run 11 "$joint" "CI - Groovy Joint Validation Build" completed "$sha"
run_artifact 10 100 "$work/cur.json"
echo '{"artifacts": []}' > "$FAKE/run-11-artifacts.json"
comment_now
check "a finished workflow without a report has no data" has "$md" "No memory report"

echo "== Stale and skipped"
reset_fake
pull_request 7 "$sha" 7.0.x
workflow_run 12 "$ci" CI completed "$older"
run_artifact 12 120 "$work/cur.json"
comment_now "$older"
check "a run of an older head commit writes nothing" test "$(writes)" == ""
reset_fake
pull_request 7 "$sha" 7.0.x
workflow_run 10 "$ci" CI completed "$sha"
workflow_run 12 "$ci" CI completed "$older"
run_artifact 10 100 "$work/cur.json"
run_artifact 12 120 "$work/joint.json"
comment_now
check "the results of an older head commit are not shown" lacks "$md" "Groovy: 1 row"
reset_fake
pull_request 7 "$sha" 7.0.x
workflow_run 10 "$ci" CI completed "$sha"
run_artifact 10 100 "$work/cur.json"
jq '.head.sha = "4444444444444444444444444444444444444444"' "$FAKE/pull-7.json" > "$FAKE/p" && mv "$FAKE/p" "$FAKE/pull-7.json"
comment_now
check "a pull request that moved on while the comment was built gets no comment" test "$(writes)" == ""
reset_fake
pull_request 7 "$sha" 7.0.x "no ci"
workflow_run 10 "$ci" CI completed "$sha"
run_artifact 10 100 "$work/cur.json"
comment_now
check "a pull request labelled no ci gets no comment" test "$(writes)" == ""
reset_fake
pull_request 7 "$sha" 7.0.x "" true
workflow_run 10 "$ci" CI completed "$sha"
run_artifact 10 100 "$work/cur.json"
comment_now
check "a draft without the run ci label gets no comment" test "$(writes)" == ""
pull_request 7 "$sha" 7.0.x "run ci" true
comment_now
check "a draft with the run ci label gets its comment" test "$(writes)" == "POST 7/comments"
reset_fake
pull_request 7 "$sha" 7.0.x
workflow_run 10 "$ci" CI completed "$sha"
echo '{"artifacts": []}' > "$FAKE/run-10-artifacts.json"
comment_now
check "without any report and without a comment, nothing is written" test "$(writes)" == ""
jq -n '[{id: 95, user: {login: "github-actions[bot]"}, body: "<!-- grails-test-memory-report -->\nan earlier commit"}]' > "$FAKE/comments.json"
comment_now
check "without any report, an existing comment is updated to say so" bash -c "[[ '$(writes)' == 'PATCH 95' ]] && grep -qF 'No memory report' '$md' && ! grep -qF 'an earlier commit' '$md'"

echo "== Untrusted artifacts"
reset_fake
pull_request 7 "$sha" 7.0.x
workflow_run 10 "$ci" CI completed "$sha"
evil=$(mktemp -d "$work/evil.XXXXXX")
mkdir -p "$evil/sub"
cp "$work/hostile.json" "$evil/test-memory-report.json"
echo 'owned' > "$evil/sub/payload.sh"
(cd "$evil" && zip -q "$FAKE/artifact-100.zip" test-memory-report.json sub/payload.sh)
jq -n '{artifacts: [{id: 100, name: "test-memory-report", expired: false, size_in_bytes: 1000}]}' > "$FAKE/run-10-artifacts.json"
(cd "$work" && comment_now)
check "only the report is taken from an archive" bash -c "! find '$work' -name payload.sh -not -path '$evil/*' | grep -q ."
check "the hostile strings of the report stay out of the comment" bash -c "! grep -qE '<script>|@maintainer|evil.example|onerror' '$md'"
reset_fake
pull_request 7 "$sha" 7.0.x
workflow_run 10 "$ci" CI completed "$sha"
run_artifact 10 100 "$work/cur.json"
jq '.artifacts[0].size_in_bytes = 999999999' "$FAKE/run-10-artifacts.json" > "$FAKE/a" && mv "$FAKE/a" "$FAKE/run-10-artifacts.json"
comment_now
check "an archive larger than the limit is not downloaded" bash -c "! grep -q 'artifacts/100/zip' '$FAKE/requests'"

echo "== Long reports"
big_rows=()
for i in $(seq 1 1500); do big_rows+=("$(row "Job $(( i % 5 ))" ":module-$i:test" $(( 100 + i % 7 )))"); done
run_report "$work/big-base.json" "${big_rows[@]}"
big_rows=()
for i in $(seq 1 1500); do big_rows+=("$(row "Job $(( i % 5 ))" ":module-$i:test" $(( i % 3 == 0 ? 400 : 100 + i % 7 )))"); done
run_report "$work/big.json" "${big_rows[@]}"
reset_fake
pull_request 7 "$sha" 7.0.x
workflow_run 10 "$ci" CI completed "$sha"
workflow_run 11 "$joint" "CI - Groovy Joint Validation Build" completed "$sha"
run_artifact 10 100 "$work/big.json"
run_artifact 11 110 "$work/big.json"
baseline_run 7.0.x 52 502 "$work/big-base.json"
baseline_run 7.0.x 54 504 "$work/big-base.json" push "$joint"
comment_now
check "a comment of two long reports stays within GitHub's limit" test "$(wc -c < "$md")" -le 65536
check "it says that the rest of the notable rows are in the step summary" has "$md" "more rows with a notable change, listed in the step summary"
check "both workflows still have their section" bash -c "grep -qF '### CI' '$md' && grep -qF '### CI - Groovy Joint Validation Build' '$md'"
check "the legend is still there" has "$md" "How to read this report"
"$report" render --baseline "$work/big-base.json" "$work/big.json" > "$work/summary.md"
check "the step summary lists every task" test "$(grep -c '`:module-' "$work/summary.md")" -eq 1500

echo
echo "$checks checks, $failures failed"
(( failures == 0 ))
