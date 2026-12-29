#!/usr/bin/env bash
# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements.  See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License.  You may obtain a copy of the License at
#
#     https://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

# Exercise the workflow's preparation step offline with synthetic release assets.
set -euo pipefail
workflow="$(dirname "$0")/../workflows/release-atr-upload.yml"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
if command -v ruby >/dev/null; then
  ruby -ryaml -e 'puts YAML.load_file(ARGV[0])["jobs"]["upload"]["steps"][0]["run"]' "$workflow" > "$work/prepare.sh"
else
  python3 -c 'import sys, yaml; print(yaml.safe_load(open(sys.argv[1]))["jobs"]["upload"]["steps"][0]["run"])' "$workflow" > "$work/prepare.sh"
fi

curl() {
  if [[ $2 == https://dist.apache.org/repos/dist/release/grails/KEYS ]]; then
    echo key
    return
  fi
  local file=$3
  [[ "$4" == "https://github.com/apache/grails-core/releases/download/$tag/$file" ]] || exit 1
  case "$file" in
    *.sha512)
      sha512sum "${file%.sha512}" > "$file"
      if [[ $fault == checksum && $file == *-docs.zip.sha512 ]]; then
        echo changed >> "${file%.sha512}"
      fi ;;
    *.asc)
      if [[ $fault == missing && $file == *-src.zip.asc ]]; then
        exit 22
      fi
      echo signature > "$file" ;;
    *.zip) echo "contents of $file" > "$file" ;;
    *) exit 1 ;;
  esac
}

gpg() {
  if [[ $2 == --import ]]; then
    grep -qx key
    return
  fi
  [[ $2 == --verify && $3 == "$4.asc" && -s $3 && -s $4 ]] || exit 1
  if [[ $fault == signature && $4 == *-bin.zip ]]; then
    exit 1
  fi
}

# Run each step in a new Bash process so errexit behaves as it does in Actions, even for expected failures.
export -f curl gpg
run_case() {
  local expected=$1
  export tag=${2##*/} fault=${3:-}
  export GITHUB_REF=$2 GITHUB_RUN_ATTEMPT=${4:-1} GITHUB_REPOSITORY=${5:-apache/grails-core}
  local dir
  dir=$(mktemp -d "$work/case.XXXXXX")
  export GITHUB_OUTPUT="$dir/output"
  if (cd "$dir" && bash "$work/prepare.sh") > "$dir/log" 2>&1; then
    [[ $expected == pass ]] || { echo "Unexpected success: $*" >&2; exit 1; }
    local v=${tag#v}
    grep -Fxq "version=$v" "$GITHUB_OUTPUT"
    [[ $(find "$dir/dist" -type f | wc -l) == 12 ]]
    for path in "sources/apache-grails-$v-src" "distribution/apache-grails-$v-bin" \
                "distribution/apache-grails-wrapper-$v-bin" "distribution/apache-grails-$v-docs"; do
      for suffix in .zip .zip.asc .zip.sha512; do
        [[ -s "$dir/dist/$path$suffix" ]]
      done
    done
  else
    [[ $expected == fail && ! -s "$GITHUB_OUTPUT" ]] || { cat "$dir/log" >&2; echo "Unexpected failure: $*" >&2; exit 1; }
  fi
}

run_case pass refs/tags/v8.0.1
run_case pass refs/tags/v8.1.0-M1
run_case pass refs/tags/v8.1.0-RC2
run_case fail refs/heads/v8.0.1
run_case fail refs/tags/v8.0.1-SNAPSHOT
run_case fail refs/tags/v8.0.1 '' 2
run_case fail refs/tags/v8.0.1 '' 1 example/grails-core
run_case fail refs/tags/v8.0.1 missing
run_case fail refs/tags/v8.0.1 checksum
run_case fail refs/tags/v8.0.1 signature
echo "ATR upload preparation checks passed."
