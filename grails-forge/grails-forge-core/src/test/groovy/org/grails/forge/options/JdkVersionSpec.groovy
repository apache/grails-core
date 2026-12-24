/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  "License"); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */

package org.grails.forge.options

import spock.lang.Specification
import spock.lang.Unroll

class JdkVersionSpec extends Specification {

    void 'test supported JDK versions'() {
        expect:
        JdkVersion.values() as List == [JdkVersion.JDK_21, JdkVersion.JDK_25, JdkVersion.JDK_27]
        JdkVersion.DEFAULT_OPTION == JdkVersion.JDK_21
    }

    @Unroll
    void 'test valueOf with supported JDK version #majorVersion'() {
        expect:
        JdkVersion.valueOf(majorVersion) == expected
        expected.majorVersion() == majorVersion

        where:
        majorVersion || expected
        21           || JdkVersion.JDK_21
        25           || JdkVersion.JDK_25
        27           || JdkVersion.JDK_27
    }

    @Unroll
    void 'test valueOf when JDK version #majorVersion is not supported'() {
        when:
        JdkVersion.valueOf(majorVersion)

        then:
        def ex = thrown(IllegalArgumentException)
        ex.message == "Unsupported JDK version: ${majorVersion}. Supported values are [21, 25, 27]"

        where:
        majorVersion << [3, 26]
    }
}
