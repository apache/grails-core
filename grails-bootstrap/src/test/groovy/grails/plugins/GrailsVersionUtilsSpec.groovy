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
package grails.plugins

import spock.lang.Specification

class GrailsVersionUtilsSpec extends Specification {

    void 'plugin version #pluginVersion satisfies the required version #requiredVersion: #valid'() {
        expect:
        GrailsVersionUtils.isValidVersion(pluginVersion, requiredVersion) == valid

        where:
        pluginVersion    | requiredVersion             || valid
        '9.0.0-SNAPSHOT' | '*'                         || true
        '1.0'            | ' * '                       || true
        null             | '1.0'                       || false
        null             | '>=1.0'                     || false
        null             | '*'                         || true
        null             | ' * '                       || true
        '1.1'            | '1.1'                       || true
        '1.1'            | '1.2'                       || false
        '1.1'            | '>=1.0'                     || true
        '0.9'            | '>=1.0'                     || false
        '9.0.0-SNAPSHOT' | '>=9.0.0-SNAPSHOT'          || true
        '9.0.0-SNAPSHOT' | '>=9.0.0'                   || false
        '9.0.0-RC1'      | '>=9.0.0-M1'                || true
        '9.0.0-M1'       | '>=9.0.0-RC1'               || false
        '9.0.0'          | '>=9.0.0 <10.0.0'           || true
        '9.9.9'          | '>=9.0.0 <10.0.0'           || true
        '10.0.0'         | '>=9.0.0 <10.0.0'           || false
        '9.1.5'          | '^9.1.2'                    || true
        '9.9.0'          | '^9.1.2'                    || true
        '10.0.0-M1'      | '^9.1.2'                    || false
        '10.0.0'         | '^9.1.2'                    || false
        '0.2.9'          | '^0.2.3'                    || true
        '0.3.0'          | '^0.2.3'                    || false
        '9.1.5'          | '~9.1.2'                    || true
        '9.2.0'          | '~9.1.2'                    || false
        '9.5.0'          | '[9.0.0,10.0.0)'            || true
        '10.0.0'         | '[9.0.0,10.0.0)'            || false
        '10.0.0'         | '[9.0.0,10.0.0]'            || true
        '9.0.0'          | '(9.0.0,10.0.0)'            || false
        '10.2.0'         | '>=9.0.0 <10.0.0 || >=10.2' || true
        '10.1.0'         | '>=9.0.0 <10.0.0 || >=10.2' || false
        '1.1'            | '1.0 > *'                   || true
        '0.9'            | '1.0 > *'                   || false
        '9.0.0-SNAPSHOT' | '9.0.0-SNAPSHOT > *'        || true
        '10.0.0-alpha.1' | '>=10.0.0-0'                || true
        '10.0.0-beta.1'  | '>=10.0.0-alpha.1 <10.0.0'  || true
        '10.0.0-rc.1'    | '>=10.0.0-beta.1'           || true
        '10.0.0-alpha.1' | '^9.1.2'                    || false
        '10.0.0+build.5' | '10.0.0'                    || true
        '10.0.0+build.5' | '>=10.0.0'                  || true
        '2.1.0.RELEASE'  | '>=2.1.0'                   || true
        '2.1.0.Final'    | '>=2.1.0'                   || true
        '2.1.0.GA'              | '>=2.1.0'                   || true
        '7.0.4.RELEASE'         | '^7.0.4'                    || true
        '1.2.3-20261201120000'  | '>=1.2.3-20261101120000'    || true
        '1.2.3-20261001120000'  | '>=1.2.3-20261101120000'    || false
        '10.5.0'                | '<11.0.0 >10.0.0'           || true
        '10.5.0'                | '<11.0.0 > 10.0.0'          || true
        '10.0.0'                | '<11.0.0 >10.0.0'           || false
        '10.0.0'                | '<11.0.0 > 10.0.0'          || false
        '11.0.0'                | '<11.0.0 >10.0.0'           || false
        '11.0.0'                | '<11.0.0 > 10.0.0'          || false
        '9.5.0'                 | '<11.0.0 > 10.0.0'          || false
        '10.5.0'                | '< 11.0.0 > 10.0.0'         || true
        '10.0.0'                | '< 11.0.0 > 10.0.0'         || false
        '11.0.0'                | '< 11.0.0 > 10.0.0'         || false
        '10.5.0'                | '<=11.0.0 > 10.0.0'         || true
        '11.0.0'                | '<=11.0.0 > 10.0.0'         || true
        '10.0.0'                | '<=11.0.0 > 10.0.0'         || false
        '10.5.0'                | '<11.0.0 > *'               || true
        '11.0.0'                | '<11.0.0 > *'               || false
        '12.0.0'                | '<11.0.0 > *'               || false
        '10.5.0'                | '>= 10.0.0 < 11.0.0'        || true
        '10.0.0'                | '>= 10.0.0 < 11.0.0'        || true
        '11.0.0'                | '>= 10.0.0 < 11.0.0'        || false
        '10.5.0'                | '^10.0.0 > 10.2.0'          || true
        '10.2.0'                | '^10.0.0 > 10.2.0'          || false
        '11.0.0'                | '^10.0.0 > 10.2.0'          || false
        '10.1.5'                | '~10.1.0 > 10.1.2'          || true
        '10.1.2'                | '~10.1.0 > 10.1.2'          || false
        '10.2.0'                | '~10.1.0 > 10.1.2'          || false
        '10.5.0'                | '= 10.5.0'                  || true
        '10.5.1'                | '= 10.5.0'                  || false
        '10.5.0'                | '== 10.5.0'                 || true
        '10.5.0'                | '<11.0.0 > 10.0.0 || >= 12.0.0' || true
        '12.0.0'                | '<11.0.0 > 10.0.0 || >= 12.0.0' || true
        '11.5.0'                | '<11.0.0 > 10.0.0 || >= 12.0.0' || false
        '1.0'                   | '1.0 > *'                   || true
        '1.0'                   | '1.0 > 2.0'                 || true
        '1.5'                   | '1.0 > 2.0'                 || true
        '2.0'                   | '1.0 > 2.0'                 || true
        '0.9'                   | '1.0 > 2.0'                 || false
        '2.1'                   | '1.0 > 2.0'                 || false
        '0.5'                   | '* > 2.0'                   || true
        '2.0'                   | '* > 2.0'                   || true
        '2.1'                   | '* > 2.0'                   || false
        '10.5.0'                | '* > *'                     || true
        '10.0.0-M2'             | '10.0.0-M1 > 10.0.0-RC1'    || true
        '10.0.0'                | '10.0.0-M1 > 10.0.0-RC1'    || false
        '4.0.1'                 | '3.0.0.BUILD-SNAPSHOT > *'  || true
        '10.5.0'                | '10.0.0+build.1 > 11.0.0+build.2' || true
        '11.1.0'                | '10.0.0+build.1 > 11.0.0+build.2' || false
        '10.5.0'                | '> =10.0.0'                       || false
        '10.5.0'                | '> <11.0.0'                       || false
        '10.5.0'                | '>=>10.9.0'                       || false
        '10.5.0'                | '<=<10.9.0'                       || false
        '10.5.0'                | '===10.5.0'                       || false
        '10.5.0'                | '^^10.5.0'                        || false
        '10.5.0'                | '~~10.5.0'                        || false
        '10.5.0'                | '>='                              || false
        '10.5.0'                | '>'                               || false
        '10.5.0'                | '>=10.0.0<11.0.0'                 || false
        '10.5.0'                | '[>=10.0.0,11.0.0)'               || false
        '10.5.0'                | '[10.0.0,<=11.0.0]'               || false
        '9.5.0'                 | '9.0.0>10.0.0'                    || true
        '8.9.0'                 | '9.0.0>10.0.0'                    || false
        '10.1.0'                | '9.0.0>10.0.0'                    || false
        '1.5'                   | '1.0>*'                           || true
        '0.9'                   | '1.0>*'                           || false
        '1.5'                   | '*>2.0'                           || true
        '2.1'                   | '*>2.0'                           || false
        '1.5'                   | '1.0> 2.0'                        || true
        '2.1'                   | '1.0> 2.0'                        || false
        '1.5'                   | '*> 2.0'                          || true
        '2.1'                   | '*> 2.0'                          || false
        '2.1'                   | '* >2.0'                          || true
        '1.5'                   | '* >2.0'                          || false
        '1.5'                   | '* > 2.0'                         || true
        '2.1'                   | '* > 2.0'                         || false
        '*'                     | '>=10.0.0'                        || false
        'unspecified'           | '<11.0.0'                         || false
        '>=10.0.0'              | '>=10.0.0'                        || false
        'unspecified'           | '*'                               || true
    }

    void 'whitespace after comparison operators in #spaced matches #compact identically'() {
        expect:
        ['9.5.0', '10.0.0', '10.1.0', '10.1.2', '10.1.5', '10.2.0', '10.5.0', '11.0.0', '11.5.0'].every { String candidate ->
            GrailsVersionUtils.isValidVersion(candidate, spaced) == GrailsVersionUtils.isValidVersion(candidate, compact)
        }

        where:
        spaced                 | compact
        '< 11.0.0'             | '<11.0.0'
        '<= 11.0.0'            | '<=11.0.0'
        '> 10.0.0'             | '>10.0.0'
        '>= 10.0.0'            | '>=10.0.0'
        '= 10.5.0'             | '=10.5.0'
        '== 10.5.0'            | '==10.5.0'
        '^ 10.1.0'             | '^10.1.0'
        '~ 10.1.0'             | '~10.1.0'
        '<11.0.0 > 10.0.0'     | '<11.0.0 >10.0.0'
        '< 11.0.0 > 10.0.0'    | '<11.0.0 >10.0.0'
        '< 11.0.0 >10.0.0'     | '<11.0.0 >10.0.0'
        '<=11.0.0 > 10.0.0'    | '<=11.0.0 >10.0.0'
        '>= 10.0.0 < 11.0.0'   | '>=10.0.0 <11.0.0'
        '> 10.0.0 <= 11.0.0'   | '>10.0.0 <=11.0.0'
        '^10.0.0 > 10.2.0'     | '^10.0.0 >10.2.0'
        '~10.1.0 > 10.1.2'     | '~10.1.0 >10.1.2'
        '<11.0.0 > *'          | '<11.0.0 >*'
    }

    void 'bounds extraction treats spaced comparators and legacy ranges consistently for #range'() {
        expect:
        GrailsVersionUtils.getLowerVersion(range) == expectedLower
        GrailsVersionUtils.getUpperVersion(range) == expectedUpper

        where:
        range                || expectedLower | expectedUpper
        '<11.0.0 >10.0.0'    || '10.0.0'      | '11.0.0'
        '<11.0.0 > 10.0.0'   || '10.0.0'      | '11.0.0'
        '< 11.0.0 > 10.0.0'  || '10.0.0'      | '11.0.0'
        '>= 10.0.0 < 11.0.0' || '10.0.0'      | '11.0.0'
        '> 10.0.0'           || '10.0.0'      | '*'
        '< 11.0.0'           || '*'           | '11.0.0'
        '= 10.5.0'           || '10.5.0'      | '10.5.0'
        '== 10.5.0'          || '10.5.0'      | '10.5.0'
        '1.0 > *'            || '1.0'         | '*'
        '1.0 > 2.0'          || '1.0'         | '2.0'
        '* > 2.0'            || '*'           | '2.0'
        '* > *'              || '*'           | '*'
        '^9.1.2'             || '9.1.2'       | '10.0.0-0'
        '^0.2.3'             || '0.2.3'       | '0.3.0-0'
        '^0.0.3'             || '0.0.3'       | '0.0.4-0'
        '~9.1.2'             || '9.1.2'       | '9.2.0-0'
        '~9'                 || '9'           | '10.0.0-0'
        '^10.0.0 > 10.2.0'   || '10.2.0'      | '11.0.0-0'
        '[9.0.0,10.0.0)'     || '9.0.0'       | '10.0.0'
        '[9.0.0,)'           || '9.0.0'       | '*'
        '>=9.0.0 <10.0.0 || >=10.2.0'         || '9.0.0'  | '*'
        '>=10.2.0 || >=9.0.0 <10.0.0'         || '9.0.0'  | '*'
        '>=9.0.0 <10.0.0 || >=10.2.0 <11.0.0' || '9.0.0'  | '11.0.0'
        '>=10.2.0 <11.0.0 || >=9.0.0 <10.0.0' || '9.0.0'  | '11.0.0'
        '^9.1.2 || ~10.2.0'                   || '9.1.2'  | '10.3.0-0'
        '~10.2.0 || ^9.1.2'                   || '9.1.2'  | '10.3.0-0'
        '<10.0.0 || >=11.0.0'                 || '*'      | '*'
        '>=11.0.0 || <10.0.0'                 || '*'      | '*'
        '>=>10.9.0'                           || '*'      | '*'
        '9.0.0>10.0.0'                        || '9.0.0'  | '10.0.0'
        '1.0> 2.0'                            || '1.0'    | '2.0'
        '*>2.0'                               || '*'      | '2.0'
        '*> 2.0'                              || '*'      | '2.0'
        '* >2.0'                              || '2.0'    | '*'
        '* > 2.0'                             || '*'      | '2.0'
        '>=1.0 <1.0 || >=10.0'                || '10.0'   | '*'
        '>1.0 <=1.0 || >=10.0'                || '10.0'   | '*'
        '[2.0,1.0] || >=10.0'                 || '10.0'   | '*'
        '(1.0,1.0] || >=10.0'                 || '10.0'   | '*'
        '2.0 > 1.0 || >=10.0'                 || '10.0'   | '*'
        '>=1.0 <1.0'                          || '*'      | '*'
        '>=1.0 <=1.0'                         || '1.0'    | '1.0'
    }

    void 'reordering disjunction branches produces identical bounds and supportsAtLeastVersion results'() {
        given:
        String a = '>=9.0.0 <10.0.0 || >=10.2.0'
        String b = '>=10.2.0 || >=9.0.0 <10.0.0'

        expect:
        GrailsVersionUtils.isValidVersion('9.5.0', a)
        GrailsVersionUtils.isValidVersion('9.5.0', b)
        GrailsVersionUtils.getLowerVersion(a) == '9.0.0'
        GrailsVersionUtils.getLowerVersion(b) == '9.0.0'
        GrailsVersionUtils.getUpperVersion(a) == '*'
        GrailsVersionUtils.getUpperVersion(b) == '*'
        GrailsVersionUtils.supportsAtLeastVersion(a, '10.0.0') == GrailsVersionUtils.supportsAtLeastVersion(b, '10.0.0')
        !GrailsVersionUtils.supportsAtLeastVersion(a, '10.0.0')
        GrailsVersionUtils.supportsAtLeastVersion(a, '9.0.0')
        GrailsVersionUtils.supportsAtLeastVersion(b, '9.0.0')
        !GrailsVersionUtils.supportsAtLeastVersion('>=>10.9.0', '10.0.0')
        GrailsVersionUtils.supportsAtLeastVersion('>=1.0 <1.0 || >=10.0', '10.0')
        !GrailsVersionUtils.supportsAtLeastVersion('>=1.0 <1.0', '1.0')
    }
}
