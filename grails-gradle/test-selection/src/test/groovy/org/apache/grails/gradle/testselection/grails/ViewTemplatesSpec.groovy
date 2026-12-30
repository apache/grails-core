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
package org.apache.grails.gradle.testselection.grails

import org.apache.grails.gradle.testselection.layout.BuildLayout
import org.apache.grails.gradle.testselection.layout.ProjectLayout
import org.apache.grails.gradle.testselection.selection.ChangedFile
import spock.lang.Specification
import spock.lang.TempDir

class ViewTemplatesSpec extends Specification {

    @TempDir
    File root

    BuildLayout layout = new BuildLayout(projects: [
            GrailsLayoutContribution.withGrailsConventions(new ProjectLayout(path: ':app', dir: 'app', sourceDirs: ['app/grails-app/controllers', 'app/src/main/groovy'])),
            GrailsLayoutContribution.withGrailsConventions(new ProjectLayout(path: ':libs-ui', dir: 'libs/ui', sourceDirs: ['libs/ui/grails-app/taglib'])),
    ])

    void setup() {
        write('app/grails-app/views/account/_search.gsp', '<g:render template="/shared/columns"/> <input/>')
        write('app/grails-app/views/account/list.gsp', '<g:render template="search"/>') // relative: its own directory, not followed
        write('app/grails-app/views/activity/list.gsp', "<g:render template='/account/search' model=\"[a: 1]\"/>")
        write('app/grails-app/views/shared/_columns.gsp', '<th/>')
        write('app/grails-app/controllers/com/example/admin/AccountAdminController.groovy', "class AccountAdminController { def list() { render(template: '/account/search') } }")
        write('app/grails-app/views/book/show.gsp', '<g:render template="/book/other"/>')
        write('docs/notes.gsp', 'template="/account/search"') // not under a views or source directory
        write('app/grails-app/conf/application.groovy', 'template = "/account/search"') // configuration, not a source directory
    }

    void 'a template change adds the screens and classes that render it, transitively, and says which template'() {
        when:
        List<ChangedFile> out = ViewTemplates.expand(root, layout, [new ChangedFile(status: 'M', path: 'app/grails-app/views/shared/_columns.gsp')])

        then:
        out*.path == ['app/grails-app/views/shared/_columns.gsp',
                      'app/grails-app/views/account/_search.gsp',
                      'app/grails-app/controllers/com/example/admin/AccountAdminController.groovy',
                      'app/grails-app/views/activity/list.gsp']
        out[1].via == 'app/grails-app/views/shared/_columns.gsp'
        out[2].via == 'app/grails-app/views/account/_search.gsp'
        out[3].via == 'app/grails-app/views/account/_search.gsp'
        out[1..3]*.status == ['M', 'M', 'M']
    }

    void 'a consumer the change set lists itself is listed once, as the real change'() {
        when:
        List<ChangedFile> out = ViewTemplates.expand(root, layout, [new ChangedFile(status: 'M', path: 'app/grails-app/views/account/_search.gsp'),
                                                                    new ChangedFile(status: 'A', path: 'app/grails-app/views/activity/list.gsp')])

        then:
        out*.path == ['app/grails-app/views/account/_search.gsp', 'app/grails-app/views/activity/list.gsp',
                      'app/grails-app/controllers/com/example/admin/AccountAdminController.groovy']
        out[1].status == 'A'
        out[1].via == null
    }

    void 'a template of one project reaches the views and tag libraries of another'() {
        given:
        write('libs/ui/grails-app/views/widgets/_badge.gsp', '<span/>')
        write('libs/ui/grails-app/taglib/com/example/ui/BadgeTagLib.groovy', "class BadgeTagLib { def badge = { out << render(template: '/widgets/badge') } }")
        write('app/grails-app/views/book/badge.gsp', '<g:render template="/widgets/badge"/>')

        when:
        List<ChangedFile> out = ViewTemplates.expand(root, layout, [new ChangedFile(status: 'M', path: 'libs/ui/grails-app/views/widgets/_badge.gsp')])

        then:
        out*.path == ['libs/ui/grails-app/views/widgets/_badge.gsp',
                      'app/grails-app/views/book/badge.gsp',
                      'libs/ui/grails-app/taglib/com/example/ui/BadgeTagLib.groovy']
    }

    void 'a deleted template still reaches the views that render it'() {
        expect:
        ViewTemplates.expand(root, layout, [new ChangedFile(status: 'D', path: 'app/grails-app/views/shared/_columns.gsp')])*.path.contains('app/grails-app/views/activity/list.gsp')
    }

    void 'the Grails conventions widen the change with the screens that render a changed template'() {
        expect:
        new GrailsSelectionConventions().expandChanges(root, layout, [new ChangedFile(status: 'M', path: 'app/grails-app/views/shared/_columns.gsp')]) ==
                ViewTemplates.expand(root, layout, [new ChangedFile(status: 'M', path: 'app/grails-app/views/shared/_columns.gsp')])
    }

    void 'without a GSP template change nothing is read'() {
        expect:
        ViewTemplates.expand(root, layout, [new ChangedFile(status: 'M', path: 'app/grails-app/views/book/show.gsp')])*.path == ['app/grails-app/views/book/show.gsp']
        ViewTemplates.expand(root, layout, [new ChangedFile(status: 'M', path: 'app/grails-app/views/order/_order.gson')])*.path == ['app/grails-app/views/order/_order.gson']
        ViewTemplates.expand(new File(root, 'missing'), layout, [new ChangedFile(status: 'M', path: 'docs/_x.gsp')])*.path == ['docs/_x.gsp']
    }

    private void write(String path, String text) {
        File f = new File(root, path)
        f.parentFile.mkdirs()
        f.text = text
    }
}
