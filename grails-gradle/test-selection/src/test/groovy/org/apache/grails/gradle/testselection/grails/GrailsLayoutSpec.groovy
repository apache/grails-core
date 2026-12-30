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
import org.apache.grails.gradle.testselection.layout.DirKind
import org.apache.grails.gradle.testselection.layout.DirMatch
import org.apache.grails.gradle.testselection.layout.ProjectLayout
import spock.lang.Specification
import spock.lang.Unroll

/** The Grails directories of a project's layout, and what a file under the views directory is. */
class GrailsLayoutSpec extends Specification {

    BuildLayout layout = new BuildLayout(projects: [
            GrailsLayoutContribution.withGrailsConventions(new ProjectLayout(path: ':', dir: '',
                    sourceDirs: ['grails-app/controllers', 'src/main/groovy'],
                    resourceDirs: ['src/main/resources', 'grails-app/views', 'grails-app/i18n', 'grails-app/conf'])),
    ])

    void 'the Grails conventions are added under the project directory once'() {
        given:
        ProjectLayout project = new ProjectLayout(path: ':app', dir: 'apps/app/', viewsDirs: ['apps/app/grails-app/views'])

        when:
        GrailsLayoutContribution.withGrailsConventions(GrailsLayoutContribution.withGrailsConventions(project))

        then:
        project.viewsDirs == ['apps/app/grails-app/views']
        project.assetsDirs == ['apps/app/grails-app/assets', 'apps/app/src/main/webapp']
        project.i18nDirs == ['apps/app/grails-app/i18n']
        project.configDirs == ['apps/app/grails-app/conf', 'apps/app/grails-app/init', 'apps/app/grails-app/migrations']
    }

    @Unroll
    void '#path is template #template of controller #controller'() {
        expect:
        DirMatch view = layout.find(path, DirKind.VIEWS)
        ViewTemplates.templatePath(view) == template
        ViewTemplates.templatePath(layout, path) == template
        ViewRule.viewController(view) == controller

        where:
        path                                           | template                  | controller
        'grails-app/views/account/_search.gsp'         | '/account/search'         | 'account'
        'grails-app/views/shipment/emails/_styles.gsp' | '/shipment/emails/styles' | 'shipment'
        'grails-app/views/layouts/_head.gsp'           | '/layouts/head'           | null
        'grails-app/views/book/show.gsp'               | null                      | 'book'
        'grails-app/views/_templates/x.gsp'            | null                      | null
        'grails-app/views/index.gsp'                   | null                      | null
        'grails-app/views/order/show.gson'             | null                      | 'order'
        'grails-app/views/order/_order.gson'           | null                      | 'order'
        'grails-app/views/order/show.gml'              | null                      | 'order'
        'grails-app/views/order/script.js'             | null                      | null
    }

    void 'a file under another kind of directory is no view and no template'() {
        when:
        DirMatch resource = layout.find('grails-app/views/book/show.gsp', DirKind.RESOURCE)

        then:
        ViewTemplates.templatePath(resource) == null
        ViewRule.viewController(resource) == null
        ViewTemplates.templatePath(layout, 'src/main/resources/_x.gsp') == null
    }
}
