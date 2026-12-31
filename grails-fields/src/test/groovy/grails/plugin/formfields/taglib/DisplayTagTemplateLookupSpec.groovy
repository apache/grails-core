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
package grails.plugin.formfields.taglib

import org.springframework.core.io.ByteArrayResource

import grails.plugin.formfields.FormFieldsTagLib
import grails.plugin.formfields.FormFieldsTemplateService
import grails.plugin.formfields.mock.Person
import grails.plugins.GrailsPluginManager
import grails.testing.web.taglib.TagLibUnitTest
import org.grails.gsp.io.GroovyPageResourceScriptSource
import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator

class DisplayTagTemplateLookupSpec extends AbstractFormFieldsTagLibSpec implements TagLibUnitTest<FormFieldsTagLib> {

    private static final String DISPLAY_WIDGET = '/_fields/person/name/displayWidget'

    private final List<String> lookups = []
    private final Set<String> existingPaths = []

    void setupSpec() {
        mockDomain(Person)
    }

    void setup() {
        GrailsConventionGroovyPageLocator locator = Stub() {
            findTemplateByPath(_) >> { String path ->
                lookups << path
                path in existingPaths ? new GroovyPageResourceScriptSource(path, new ByteArrayResource('TEMPLATE'.bytes)) : null
            }
        }
        config.put(FormFieldsTemplateService.DISABLE_LOOKUP_CACHE, true)
        tagLib.formFieldsTemplateService = new FormFieldsTemplateService(
                grailsApplication: grailsApplication,
                groovyPageLocator: locator,
                pluginManager: applicationContext.getBean(GrailsPluginManager))
    }

    void cleanup() {
        config.remove(FormFieldsTemplateService.DISABLE_LOOKUP_CACHE)
    }

    void 'a display widget is not looked up again to render it with the attributes #attributes'() {
        given:
        addTemplate(DISPLAY_WIDGET, '[${label}:${value}:${attrs.extra}]')

        when:
        String result = display(attributes + ' extra="more"')

        then:
        result == '[Name:Bart Simpson:more]'
        lookups.count(DISPLAY_WIDGET) == expectedLookups

        and: 'a style and a wrapper that have no template are looked up once'
        List<String> misses = lookups.findAll { !it.endsWith('/displayWidget') }
        misses.size() == misses.toSet().size()
        misses.any { it.endsWith('/displayWrapper') }
        misses.any { it.endsWith('/displayWidget-table') } == styled

        where: 'the widget handed to the template has no style of its own, so it is looked up for the default one'
        attributes               || expectedLookups | styled
        ''                       || 1               | false
        'displayStyle="default"' || 1               | false
        'displayStyle="table"'   || 2               | true
    }

    void 'the widget handed to a display widget has the template of its own style'() {
        given:
        addTemplate(DISPLAY_WIDGET, 'default(${widget})')
        addTemplate(DISPLAY_WIDGET + '-table', 'table(${widget})')

        expect:
        display(attributes) == expected

        where:
        attributes                                          || expected
        ''                                                  || 'default(default())'
        'displayStyle="table"'                              || 'table(default())'
        'widget-displayStyle="table"'                       || 'default(table())'
        'displayStyle="table" widget-displayStyle="table"' || 'table(table())'
    }

    void 'the display widget is looked up once for a tag with a body and no wrapper'() {
        given:
        addTemplate(DISPLAY_WIDGET, '${widget}|${value}')

        when:
        String result = applyTemplate('<f:display bean="person" property="name">${value.reverse()}</f:display>', [person: personInstance])

        then:
        result == 'nospmiS traB|nospmiS traB'
        lookups.count(DISPLAY_WIDGET) == 1
    }

    private String display(String attributes) {
        applyTemplate("<f:display bean=\"person\" property=\"name\" $attributes/>", [person: personInstance])
    }

    private void addTemplate(String path, String content) {
        existingPaths << path
        int name = path.lastIndexOf('/') + 1
        views[path.substring(0, name) + '_' + path.substring(name) + '.gsp'] = content
    }
}
