#!/usr/bin/env bash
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
set -euo pipefail

RELEASE_TAG=$1
DOWNLOAD_LOCATION="${2:-downloads}"
SCRIPT_DIR=$( cd -- "$( dirname -- "${BASH_SOURCE[0]}" )" &> /dev/null && pwd )

if [ -z "${RELEASE_TAG}" ]; then
  echo "Usage: $0 [release-tag] <optional download location>"
  exit 1
fi

VERSION=${RELEASE_TAG#v}

cd $DOWNLOAD_LOCATION
ZIP_FILE=$(ls "apache-grails-${VERSION}-bin.zip" 2>/dev/null | head -n 1)

if [ -z "$ZIP_FILE" ]; then
  echo "Error: Could not find apache-grails-${VERSION}-bin.zip in $DOWNLOAD_LOCATION"
  exit 1
fi

export GRAILS_GPG_HOME=$(mktemp -d)
cleanup() {
  rm -rf "${GRAILS_GPG_HOME}"
}
trap cleanup EXIT

error() {
  echo "❌ CLI Verification failed ❌"
  exit 1
}
trap error ERR

echo "Verifying checksum..."
shasum -a 512 -c "apache-grails-${VERSION}-bin.zip.sha512"
echo "✅ Checksum Verified"

echo "Importing GPG key to independent GPG home ..."
gpg --homedir "${GRAILS_GPG_HOME}" --import "${SCRIPT_DIR}/../../KEYS"
echo "✅ GPG Key Imported"

echo "Verifying GPG signature..."
gpg --homedir "${GRAILS_GPG_HOME}" --verify "apache-grails-${VERSION}-bin.zip.asc" "apache-grails-${VERSION}-bin.zip"
echo "✅ GPG Verified"

SRC_DIR="apache-grails-${VERSION}-bin"
rm -rf "${SRC_DIR}" || true
echo "Extracting zip file..."
unzip -q "apache-grails-${VERSION}-bin.zip"

if [ ! -d "${SRC_DIR}" ]; then
  echo "Error: Expected extracted folder '${SRC_DIR}' not found."
  exit 1
fi

echo "Checking for required files existence..."
REQUIRED_FILES=("LICENSE" "NOTICE")

for FILE in "${REQUIRED_FILES[@]}"; do
  if [ ! -f "${SRC_DIR}/$FILE" ]; then
    echo "❌ Missing required file: $FILE"
    exit 1
  fi

  echo "✅ Found required file: $FILE"
done

# If LICENSE or NOTICE refer to a file in the licenses directory (for example
# "See licenses/LICENSE-MIT.txt for the full license terms." or
# "For details, see licenses/asm-license.txt."), that file must exist in the cli distribution
# at the referenced path relative to the distribution root. A reference is licenses/, or
# ./licenses/, where it does not go on from a longer path or a URL, so it is also found in
# quotes or parentheses, and it runs to the next white space or the end of the line, less the
# closing punctuation there: any of . , ; : ! ? ) ] } " ' ` * and >. Every other character,
# such as an @ or a letter that is not ASCII, is part of the path, so a reference to a file
# that the distribution lacks fails, rather than being taken for a shorter path that it has.
# A reference that ends in / must be a directory, and any other must be a file. The text is
# split into words first, so that a reference ends with its word, and read byte by byte
# (LC_ALL=C), so that the check does not depend on the locale and matches verifyBundledLicenses.
echo "Checking for referenced license files existence..."
REFERENCE_PATTERN='(^|[^[:alnum:]_./+@-])(\./)?licenses/.*'
CLOSING_PUNCTUATION=$'[]).,;:!?}"\'`*>]+$'
MISSING_REFERENCED_LICENSES=()
for META_FILE in LICENSE NOTICE; do
  while IFS= read -r REFERENCED_LICENSE; do
    [ -z "${REFERENCED_LICENSE}" ] && continue
    if [[ "${REFERENCED_LICENSE}" == */ ]]; then FILE_TEST=-d; else FILE_TEST=-f; fi
    if [ ! "${FILE_TEST}" "${SRC_DIR}/${REFERENCED_LICENSE}" ]; then
      MISSING_REFERENCED_LICENSES+=("${META_FILE} references '${REFERENCED_LICENSE}' but ${REFERENCED_LICENSE} does not exist")
    else
      echo "✅ Found referenced license file: ${REFERENCED_LICENSE} (from ${META_FILE})"
    fi
  done < <(LC_ALL=C grep -oE '[^[:space:]]+' "${SRC_DIR}/${META_FILE}" | LC_ALL=C grep -oE "${REFERENCE_PATTERN}" |
    LC_ALL=C grep -oE 'licenses/.*' | LC_ALL=C sed -E "s/${CLOSING_PUNCTUATION}//" | LC_ALL=C sort -u)
done

if ((${#MISSING_REFERENCED_LICENSES[@]})); then
  printf '❌ %s\n' "${MISSING_REFERENCED_LICENSES[@]}"
  exit 1
fi

export GRAILS_REPO_URL=https://repository.apache.org/content/groups/staging
cd "${SRC_DIR}/bin"
echo "Checking that the distribution has the grails command and no other ..."
for REMOVED in grails-shell-cli grails-shell-cli.bat grails-forge-cli grails-forge-cli.bat; do
  if [ -e "${REMOVED}" ]; then
    echo "❌ ${REMOVED} is in the distribution: the grails command is the only one since Grails 10"
    exit 1
  fi
done
for REQUIRED in grails grails.bat; do
  if [ ! -f "${REQUIRED}" ]; then
    echo "❌ Missing required file: bin/${REQUIRED}"
    exit 1
  fi
done
if ! grep -q 'org.apache.grails.forge.cli.GrailsCli' grails; then
  echo "❌ The grails command does not start org.apache.grails.forge.cli.GrailsCli"
  exit 1
fi
echo "✅ Only the grails command is in the distribution"

echo "Checking the grails command ..."
./grails --version
./grails help > /dev/null
echo "✅ The grails command starts"

./grails create-app -x -g mongodb -f gradle-settings-file ForgeApp
echo "✅ Generated Forge App"

echo "Verifying Forge App dependencies resolve ..."
DEP_OUTPUT=$(cd ForgeApp && ./gradlew dependencies 2>&1) || { echo "❌ Forge App dependency resolution failed"; exit 1; }
if echo "$DEP_OUTPUT" | grep -q 'FAILED'; then
  echo "❌ Forge App has unresolvable dependencies:"
  echo "$DEP_OUTPUT" | grep 'FAILED'
  exit 1
fi
echo "✅ Forge App dependencies resolved"

echo "✅✅✅ All cli binary distribution checks passed successfully for Apache Grails ${VERSION}."