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

set -e

echo "Setting new version in GrailsUtilsTests.java: ${NEXT_VERSION}-SNAPSHOT"
sed -i "s/assertEquals(\".*$/assertEquals(\"${NEXT_VERSION}-SNAPSHOT\", GrailsUtil.getGrailsVersion());/" "${GITHUB_WORKSPACE}/grails-core/src/test/groovy/grails/util/GrailsUtilTests.java"
sed -n "/assertEquals(\".*/p" "${GITHUB_WORKSPACE}/grails-core/src/test/groovy/grails/util/GrailsUtilTests.java"
git add "${GITHUB_WORKSPACE}/grails-core/src/test/groovy/grails/util/GrailsUtilTests.java"

GSP_SCRIPT="${GITHUB_WORKSPACE}/grails-test-examples/gsp-spring-boot/script/app.groovy"
echo "Setting new version in the GSP Spring Boot script example: ${NEXT_VERSION}-SNAPSHOT"
sed -i "s/^@Grab('org.apache.grails:grails-gsp-spring-boot:.*')$/@Grab('org.apache.grails:grails-gsp-spring-boot:${NEXT_VERSION}-SNAPSHOT')/" "${GSP_SCRIPT}"
grep -q "^@Grab('org.apache.grails:grails-gsp-spring-boot:${NEXT_VERSION}-SNAPSHOT')$" "${GSP_SCRIPT}"
sed -n "/^@Grab(/p" "${GSP_SCRIPT}"
git add "${GSP_SCRIPT}"
