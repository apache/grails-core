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
package org.apache.grails.gradle.testselection.selection

import spock.lang.Specification

class ChangedFileSpec extends Specification {

    void 'a rename is a deletion of the old path and an addition of the new one, a copy is an addition'() {
        expect:
        ChangedFile.parse('R092\tapp/grails-app/services/com/example/OldService.groovy\tapp/grails-app/services/com/example/NewService.groovy') ==
                [new ChangedFile(status: 'D', path: 'app/grails-app/services/com/example/OldService.groovy'),
                 new ChangedFile(status: 'A', path: 'app/grails-app/services/com/example/NewService.groovy')]
        ChangedFile.parse('C075\ta.gsp\tb.gsp') == [new ChangedFile(status: 'A', path: 'b.gsp')]
        ChangedFile.parse('M\tcommon/build.gradle') == [new ChangedFile(status: 'M', path: 'common/build.gradle')]
    }

    void 'the whole name-status output is parsed, blank lines skipped'() {
        when:
        List<ChangedFile> changes = ChangedFile.parseAll('M\ta.groovy\n\nD\tb.groovy\nR100\tc.gsp\td.gsp\n')

        then:
        changes*.path == ['a.groovy', 'b.groovy', 'c.gsp', 'd.gsp']
        changes*.status == ['M', 'D', 'D', 'A']
        changes[1].deleted
        changes[3].added
        !changes[0].added && !changes[0].deleted
    }

    void 'a list of changes takes name-status lines and bare paths, which are modifications, and skips blanks and comments'() {
        when:
        List<ChangedFile> changes = ChangedFile.parseList('# from a tool\nA\tnew/File.groovy\n\n  app/src/Changed.groovy  \nR100\told.gsp\tnew.gsp\n')

        then:
        changes == [new ChangedFile(status: 'A', path: 'new/File.groovy'), new ChangedFile(status: 'M', path: 'app/src/Changed.groovy'),
                    new ChangedFile(status: 'D', path: 'old.gsp'), new ChangedFile(status: 'A', path: 'new.gsp')]
    }

    void 'a line that is not name-status output is refused'() {
        when:
        ChangedFile.parse('just a path')

        then:
        thrown(IllegalArgumentException)
    }
}
