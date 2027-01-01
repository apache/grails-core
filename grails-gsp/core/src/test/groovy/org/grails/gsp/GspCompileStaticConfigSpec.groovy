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

package org.grails.gsp

import spock.lang.Specification

import org.springframework.context.support.GenericApplicationContext

import grails.config.Config
import grails.core.GrailsApplication
import grails.core.GrailsClass
import grails.core.gsp.GrailsTagLibClass
import org.grails.config.PropertySourcesConfig
import org.grails.core.gsp.DefaultGrailsTagLibClass
import org.grails.gsp.compiler.GroovyPageParser
import org.grails.taglib.TagLibraryLookup

/**
 * Verifies that `grails.views.gsp.compileStatic` acts as an application-wide default,
 * so that pages compile statically without each one carrying a `compileStatic` directive.
 */
class GspCompileStaticConfigSpec extends Specification {

    private static final String UNTYPED = '<g:set var="n" value="${1}"/><g:set var="l" value="${[1]}"/>'
    private static final String TYPED =
            '<g:set type="int" var="n" value="${1}"/><g:set type="java.util.List" var="l" value="${[1]}"/>'


    void 'every page compiles statically when the config default is enabled'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when:
        GroovyPageTemplate template = compile(engine, '${message(code:\'World\')}')

        then:
        template.metaInfo.compilationException == null
        template.metaInfo.compileStaticMode
        render(template) == 'Hello World'
    }

    void 'pages compile dynamically when the config default is absent'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor([:])

        when:
        GroovyPageTemplate template = compile(engine, '${message(code:\'World\')}')

        then:
        !template.metaInfo.compileStaticMode
        render(template) == 'Hello World'
    }

    void 'a page carrying an unrelated directive still honours the config default'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when:
        GroovyPageTemplate template = compile(engine, '<%@ page contentType="text/html" %>${message(code:\'World\')}')

        then:
        template.metaInfo.compileStaticMode
        render(template) == 'Hello World'
    }

    void 'a page can opt out of the config default'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when:
        GroovyPageTemplate template = compile(engine, '<%@ page compileStatic="false" %>${message(code:\'World\')}')

        then:
        !template.metaInfo.compileStaticMode
        render(template) == 'Hello World'
    }

    void 'additional tag library namespaces can be allowed from config as a comma separated string'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.taglibs': 'firsttaglib, sometaglib')

        when:
        GroovyPageTemplate template = compile(engine, '${sometaglib.something([a: 1])}')

        then:
        template.metaInfo.compilationException == null
        template.metaInfo.compileStaticMode
    }

    void 'additional tag library namespaces can be allowed from config as a list'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.taglibs': ['firsttaglib', 'sometaglib'])

        when:
        GroovyPageTemplate template = compile(engine, '${sometaglib.something([a: 1])}')

        then:
        template.metaInfo.compilationException == null
        template.metaInfo.compileStaticMode
    }

    void 'namespaces allowed by config are added to the default namespaces'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.taglibs': ['sometaglib'])

        when:
        GroovyPageTemplate template = compile(engine, '${g.message(code:\'World\')}')

        then:
        template.metaInfo.compilationException == null
        render(template) == 'Hello World'
    }

    void 'the model directive declares the model of a page and implies static compilation'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor([:])

        when:
        GroovyPageTemplate template = compile(engine, '<%@ page model="Date date" %>${date.time}')

        then:
        template.metaInfo.compileStaticMode
        render(template, [date: new Date(123L)]) == '123'
    }

    void 'the model directive declares several variables separated by semicolons'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor([:])

        when:
        GroovyPageTemplate template = compile(engine, '<%@ page model="Date first; Date second" %>${first.time}-${second.time}')

        then:
        render(template, [first: new Date(123L), second: new Date(456L)]) == '123-456'
    }

    void 'the taglibs directive allows extra namespaces for a single page'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor([:])

        when:
        GroovyPageTemplate template = compile(engine,
                '<%@ page compileStatic="true" taglibs="sometaglib" %>${sometaglib.something([a: 1])}')

        then:
        template.metaInfo.compilationException == null
        template.metaInfo.compileStaticMode
    }

    void 'the framework supplied names a page never declares are typed'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when:
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException == null

        where:
        source << [
                '${params.id}',
                '${params.int(\'max\')}',
                '${params.long(\'id\')}',
                '${params.boolean(\'active\')}',
                '${flash.message}',
                '${controllerName}',
                '${actionName}',
                '${namespace}',
                '${grailsApplication.config}',
                '${applicationContext.displayName}',
                '<% if (params.id) { %>x<% } %>',
                '${params.id ? \'y\' : \'n\'}',
        ]
    }

    void 'a framework supplied name reads the value bound for the page'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when:
        GroovyPageTemplate template = compile(engine, '${params.id}-${controllerName}')

        then:
        render(template, [params: [id: '7'], controllerName: 'book']) == '7-book'
    }

    void 'a framework supplied name is null when nothing bound it'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when:
        GroovyPageTemplate template = compile(engine, '[${controllerName}]')

        then:
        render(template) == '[null]'
    }

    void 'a page may still declare a model variable named after a framework supplied name'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when:
        GroovyPageTemplate template = compile(engine, '<%@ page model="Map flashOfMine" %>${flashOfMine.id}')

        then:
        template.metaInfo.compilationException == null
        render(template, [flashOfMine: [id: '9']]) == '9'
    }

    void 'a page declaring a framework supplied name in its model gets its own declaration'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'the page has spoken for the name, so nothing is written over it'
        GroovyPageTemplate template = compile(engine, '<%@ page model="Map params" %>${params.id}')

        then:
        template.metaInfo.compilationException == null
        render(template, [params: [id: '9']]) == '9'
    }

    void 'the build can state compileStatic as a system property so both compile paths agree'() {
        given:
        System.setProperty(GroovyPageParser.CONFIG_PROPERTY_GSP_COMPILESTATIC, 'true')
        GroovyPagesTemplateEngine engine = engineFor([:])

        when: 'no configuration says anything'
        GroovyPageTemplate template = compile(engine, '${message(code:\'World\')}')

        then:
        template.metaInfo.compileStaticMode
        render(template) == 'Hello World'

        cleanup:
        System.clearProperty(GroovyPageParser.CONFIG_PROPERTY_GSP_COMPILESTATIC)
    }

    void 'the system property replaces what configuration said'() {
        given:
        System.setProperty(GroovyPageParser.CONFIG_PROPERTY_GSP_COMPILESTATIC, 'false')
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when:
        GroovyPageTemplate template = compile(engine, '${message(code:\'World\')}')

        then:
        !template.metaInfo.compileStaticMode

        cleanup:
        System.clearProperty(GroovyPageParser.CONFIG_PROPERTY_GSP_COMPILESTATIC)
    }

    void 'a page directive still decides for the page that carries it'() {
        given:
        System.setProperty(GroovyPageParser.CONFIG_PROPERTY_GSP_COMPILESTATIC, 'true')
        GroovyPagesTemplateEngine engine = engineFor([:])

        when:
        GroovyPageTemplate template = compile(engine, '<%@ page compileStatic="false" %>${message(code:\'World\')}')

        then:
        !template.metaInfo.compileStaticMode

        cleanup:
        System.clearProperty(GroovyPageParser.CONFIG_PROPERTY_GSP_COMPILESTATIC)
    }

    void 'a name a page introduces with a tag does not have to be declared again'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when:
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException == null

        where:
        source << [
                '<g:set var="total" value="${1}"/>${total}',
                '<g:set var="total" value="${1}"/>${total.intValue()}',
                '<g:set var="rows" value="${[]}"/><g:each in="${rows}" var="row">${row.name}</g:each>',
                '<g:set var="rows" value="${[]}"/><g:each in="${rows}">${it.name}</g:each>',
                '<g:each in="${[]}" var="book" status="i">${i}. ${book.title}</g:each>',
                '<g:eachError bean="${[:]}" var="error">${error.field}</g:eachError>',
                '<g:set var="showNav" value="${true}"/><g:if test="${showNav}">x</g:if>',
                '<g:set var="a" value="${[:]}"/><g:set var="b" value="${a.k}"/>${b.deeper}',
        ]
    }

    void 'g:each without explicit var compiles and renders under strict mode without leaking it elsewhere'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)

        when:
        GroovyPageTemplate withEach = compile(engine, '<%@ page model="List<Date> dates" %><g:each in="${dates}">${it.getTime()},</g:each>')
        GroovyPageTemplate withoutEach = compile(engine, '<%@ page model="List<Date> dates" %>${it}')

        then:
        withEach.metaInfo.compilationException == null
        render(withEach, [dates: [new Date(10L), new Date(20L)]]) == '10,20,'
        withoutEach.metaInfo.compilationException.message.contains('The variable [it] is undeclared.')
    }

    void 'strict mode rejects it outside an implicit iteration tag body'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)

        when:
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException != null
        template.metaInfo.compilationException.message.contains('The variable [it] is undeclared.')

        where:
        source << [
                '<%-- <g:each> --%>${it}',
                '<x:each/>${it}',
                '<g:each in="${[1, 2]}">${it}</g:each>:${it}',
                '<g:each in="${it}">${it}</g:each>',
        ]
    }

    void 'implicit it in g:each does not weaken type checking of closure it parameters under strict mode'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)

        when:
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException != null
        template.metaInfo.compilationException.message.contains(expectedError)

        where:
        source                                                                                                                   || expectedError
        '<%@ page model="List<String> items" %><g:each in="${items}">${it}</g:each>${items.collect { it.foo }}'                  || 'No such property: foo for class: java.lang.String'
        '<%@ page model="List<String> items" %><g:each in="${items}">${items.collect { it.foo }}</g:each>'                       || 'No such property: foo for class: java.lang.String'
        '<%@ page model="List<String> items" %><g:each in="${items}">${items.collect { it.substring(1).noSuchMethod() }}</g:each>' || 'Cannot find matching method java.lang.String#noSuchMethod()'
        '<%@ page model="String it = \'outer\'; List<String> items" %><g:each in="${items}">${items.collect { it.foo }}</g:each>' || 'No such property: foo for class: java.lang.String'
        '<%@ page model="String it = \'outer\'" %>${it.nonExistent}<g:each in="${[\'inner\']}">${it}</g:each>'                   || 'No such property: nonExistent for class: java.lang.String'
    }

    void 'strict mode supports chained method calls and property accesses on implicit it'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)

        when:
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException == null
        render(template, model) == expected

        where:
        source                                                                                              || model                                             || expected
        '<g:each in="${[\' hello \']}">${it.substring(1).trim().toUpperCase()}</g:each>'                    || [:]                                               || 'HELLO'
        '<g:each in="${[[a: [b: [c: \'deep\']]]]}">${it.a.b.c}</g:each>'                                    || [:]                                               || 'deep'
        '<g:each in="${[[a: \' hi \']]}">${it.a.trim().toUpperCase()}</g:each>'                             || [:]                                               || 'HI'
        '<g:each in="${[\'hello\']}">${it.substring(1).bytes.length}</g:each>'                              || [:]                                               || '4'
        '<g:each in="${[[a: [b: \'hi\']]]}">${it.get(\'a\').b.toUpperCase()}</g:each>'                      || [:]                                               || 'HI'
        '<g:each in="${[\' hello \', null]}">${it?.substring(1)?.trim()?.toUpperCase()},</g:each>'          || [:]                                               || 'HELLO,null,'
        '<g:collect in="${[\' hello \']}" expr="it">${it.substring(1).trim().toUpperCase()}</g:collect>'    || [:]                                               || 'HELLO'
        '<g:findAll in="${[\' hello \']}" expr="true">${it.substring(1).trim().toUpperCase()}</g:findAll>'  || [:]                                               || 'HELLO'
        '<g:grep in="${[\' hello \']}" filter="${~/.*hello.*/}">${it.substring(1).trim().toUpperCase()}</g:grep>' || [:]                                         || 'HELLO'
        '<%@ page model="List<String> items" %><g:each in="${items}">${it.substring(1).trim().toUpperCase()}</g:each>' || [items: [' world ']]                  || 'WORLD'
    }

    void 'strict mode supports implicit it inside nested loops and tag bodies'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)

        when:
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException == null
        render(template) == expected

        where:
        source                                                                                     || expected
        '<g:each in="${[1]}"><g:each in="${[2]}">${it}</g:each>:${it}</g:each>'                    || '2:1'
        '<g:if test="${true}"><g:each in="${[\'a\', \'b\']}">${it}</g:each></g:if>'                || 'ab'
        '<g:link action="index"><g:each in="${[\'a\', \'b\']}">${it}</g:each></g:link>'            || '<a href="/index">ab</a>'
        '<g:each in="${[\'a\', \'b\']}"><g:link action="index">${it}</g:link></g:each>'            || '<a href="/index">a</a><a href="/index">b</a>'
    }

    void 'implicit it shadows a declared model field named it inside iteration tags while preserving it outside'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)

        when:
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException == null
        render(template, model) == expected

        where:
        source                                                                                                                                                                                  || model                  || expected
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}">${it}</g:each>:${it}'                                                                                       || [:]                    || 'outer:inner:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}">${it}</g:each>:${it}'                                                                                       || [it: 'supplied']       || 'supplied:inner:supplied'
        '<%@ page model="Date it = new Date(123L)" %>${it.time}:<g:each in="${[\' hello \']}">${it.substring(1).trim().toUpperCase()}</g:each>:${it.time}'                                      || [:]                    || '123:HELLO:123'
        '<%@ page model="List<String> it" %><g:each in="${it}">${it.toUpperCase()},</g:each>:${it.size()}'                                                                                      || [it: ['a', 'b']]       || 'A,B,:2'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[[name: \'O\', items: [\'I1\', \'I2\']]]}">${it.name}(<g:each in="${it.items}">${it},</g:each>):${it.name}</g:each>:${it}' || [:]                    || 'outer:O(I1,I2,):O:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:collect in="${[\'a\', \'b\']}" expr="it.toUpperCase()">${it},</g:collect>:${it}'                                                     || [:]                    || 'outer:A,B,:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:findAll in="${[\'alpha\', \'beta\']}" expr="it.startsWith(\'a\')">${it},</g:findAll>:${it}'                                          || [:]                    || 'outer:alpha,:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:grep in="${[\'alpha\', \'beta\']}" filter="${~/^b.*/}">${it},</g:grep>:${it}'                                                        || [:]                    || 'outer:beta,:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}"><g:link action="${it}">${it}</g:link></g:each>:${it}'                                                       || [:]                    || 'outer:<a href="/inner">inner</a>:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}">${this.it}/${it}</g:each>:${it}'                                                                            || [:]                    || 'outer:outer/inner:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}">${[1, 2].collect { n -> "${n}-${it}" }.join(\',\')}</g:each>:${it}'                                         || [:]                    || 'outer:1-inner,2-inner:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}"><% it = \'updated\' %>${it}</g:each>:${it}'                                                                 || [:]                    || 'outer:updated:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}">${(it = 7)}|${it}</g:each>:${it}'                                                                           || [:]                    || 'outer:7|7:outer'
        '<%@ page model="String it = \'outer\'" %><% int counter = 10 %>${it}:<g:each in="${[\'inner\']}">${(it = counter++)}|${it}|${counter}</g:each>:${it}'                                   || [:]                    || 'outer:10|10|11:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}">${(it = \' hello \').trim()}|${it}</g:each>:${it}'                                                          || [:]                    || 'outer:hello| hello :outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}"><% def x = (it = \'chained\') %>${x}|${it}</g:each>:${it}'                                                  || [:]                    || 'outer:chained|chained:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}">${[1, 2].collect { n -> (it = n) }.join(\',\')}|${it}</g:each>:${it}'                                      || [:]                    || 'outer:1,2|2:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}"><% def b; (it, b) = [5, 6] %>${it},${b}</g:each>:${it}'                                                    || [:]                    || 'outer:5,6:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}"><% def b; (b, it) = [5, 6] %>${b},${it}</g:each>:${it}'                                                    || [:]                    || 'outer:5,6:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}"><% def b; (it, b) = [it, 6] %>${it},${b}</g:each>:${it}'                                                   || [:]                    || 'outer:inner,6:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}"><% (it, it) = [5, 6] %>${it}</g:each>:${it}'                                                                || [:]                    || 'outer:6:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[null, \'kept\']}">${(it ?= \'fallback\')}|${it},</g:each>:${it}'                                                         || [:]                    || 'outer:fallback|fallback,kept|kept,:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[[a: 1]]}"><% it.a = 2 %>${it.a}</g:each>:${it}'                                                                          || [:]                    || 'outer:2:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'outerLoop\']}"><g:each in="${[\'innerLoop\']}">${(it = 7)}|${it}</g:each>:${it}</g:each>:${it}'                        || [:]                    || 'outer:7|7:outerLoop:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'outerLoop\']}"><g:each in="${[\'innerLoop\']}"><% def b; (it, b) = [5, 6] %>${it},${b}</g:each>:${it}</g:each>:${it}'  || [:]                    || 'outer:5,6:outerLoop:outer'
        '<%@ page model="String it = \'outer\'" %><% int calls = 0; def pair = { -> calls++; [5, 6] } %>${it}:<g:each in="${[\'inner\']}"><% def b; (it, b) = pair() %>${it},${b}|${calls}</g:each>:${it}' || [:]          || 'outer:5,6|1:outer'
        '<%@ page model="String it = \'outer\'" %>${it}:<g:each in="${[\'inner\']}"><% def b; def res = ((it, b) = [5, 6]) %>${res}|${it},${b}</g:each>:${it}'                                  || [:]                    || 'outer:[5, 6]|5,6:outer'
        '<%@ page model="String it = \'outer\'" %><g:each in="${[\'inner\']}"><% def (it, b) = [5, 6]; out.print("${it},${b}") %></g:each>:${it}'                                               || [:]                    || '5,6:outer'
        '<%@ page model="String it = \'outer\'" %><g:each in="${[\'inner\']}"><% def it = \'local\'; out.print(it) %></g:each>:${it}'                                                            || [:]                    || 'local:outer'
        '<%@ page model="String it = \'outer\'; List<String> items" %><g:each in="${[\'inner\']}">${items.collect { it.toUpperCase() }.join(\',\')}:${items.collect { it -> it.toLowerCase() }.join(\',\')}:${it}</g:each>:${it}' || [items: ['a', 'B']] || 'A,B:a,b:inner:outer'
    }

    void 'operators on implicit it inside g:each report unknown type even when a model field named it exists'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)

        when:
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException != null
        template.metaInfo.compilationException.message.contains('is not known here')
        !template.metaInfo.compilationException.message.contains('BUG!')
        !template.metaInfo.compilationException.message.contains('groovy.lang.Binding')

        where:
        source << [
                '<%@ page model="String it = \'outer\'" %><g:each in="${[1, 2]}">${it + 1}</g:each>',
                '<%@ page model="String it = \'outer\'" %><g:each in="${[\'a\']}"><% it += \'b\' %>${it}</g:each>',
                '<%@ page model="String it = \'outer\'" %><g:each in="${[1, 2]}">${it[0]}</g:each>',
                '<%@ page model="Date it = new Date(0L)" %><g:each in="${[1, 2]}">${it * 2}</g:each>',
        ]
    }

    void 'a quote inside an expression in a meta tag does not run the compile out of stack'() {
        given: 'a page shaped like the one that stopped an application compiling, under strict so that a name ' +
                'the scan missed would be reported as undeclared'
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)
        String source = '''<html><head><meta property="og:title" content="${'Untitled'.replaceAll('"','\\'')}" /></head><body>''' +
                ('<p class="c" data-x=\'y\'>text with "quotes" and \'more\'</p>\n' * 5000) +
                '<g:set var="total" value="${1}"/>${total}</body></html>'

        and: 'a thread with a small stack: before the scan was a single pass, the layout preprocessor ' +
                'turned the meta into a namespaced tag and the page scope pattern recursed through the rest of the page'
        GroovyPageTemplate template = null
        Throwable failure = null
        Thread thread = new Thread(null, {
            try {
                template = compile(engine, source)
            } catch (Throwable t) {
                failure = t
            }
        }, 'small-stack', 256 * 1024)

        when:
        thread.start()
        thread.join()

        then: 'it compiles, and the name introduced at the end of the page was still found'
        failure == null
        template.metaInfo.compilationException == null
    }

    void 'a page that declares nothing reads what it is rendered with'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'nothing said what these are, so nothing here can say they are wrong'
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException == null

        where:
        source << [
                '${undeclaredModelVariable}',
                '${undeclaredModelVariable.id}',
                '${undeclaredModelVariable.some(1)}',
                '${sometaglib.something([a: 1])}',
                '${grailsApplication.controllerClasses.toList().sort { it.fullName }}',
        ]
    }

    void 'a page that declares its model is held to it'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor([:])

        when: 'declaring a model states what the page is rendered with'
        GroovyPageTemplate template = compile(engine, '<%@ page model="Date date" %>${undeclaredModelVariable}')

        then:
        template.metaInfo.compilationException.message.contains('The variable [undeclaredModelVariable] is undeclared.')
    }

    void 'strict holds a page to what it declares even where it declares no model'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)

        when:
        GroovyPageTemplate template = compile(engine, '${undeclaredModelVariable}')

        then:
        template.metaInfo.compilationException.message.contains('The variable [undeclaredModelVariable] is undeclared.')
    }

    void 'the servlet scopes carry their own types'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)

        when: 'read under strict, so nothing is resolving these dynamically'
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException == null

        where:
        source << [
                '${request.contextPath}',
                '${request.getAttribute(\'x\')}',
                '${response.status}',
                '${session?.id}',
                '${application.serverInfo}',
                '${servletContext.serverInfo}',
                '${webRequest.currentRequest}',
        ]
    }

    void 'a mistyped member of a scope that carries its type is reported under strict'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)

        when:
        GroovyPageTemplate template = compile(engine, '${request.contextPathTypo}')

        then:
        template.metaInfo.compilationException.message.contains('No such property: contextPathTypo')
    }

    void 'an operator on a closure parameter of no known type is reported by type checking'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'nothing declared or resolved it -- type checking simply inferred Object'
        GroovyPageTemplate template = compile(engine, source)

        then: 'reported here, rather than reaching the class writer'
        template.metaInfo.compilationException.message.contains('is not known here')
        !template.metaInfo.compilationException.message.contains('BUG!')
        !template.metaInfo.compilationException.message.contains('Cannot access method')

        where:
        source << [
                '<g:set var="rows" value="${[[a: 1]]}"/>${rows.withIndex().collect { r, i -> r + [n: i] }}',
                '<g:set var="rows" value="${[1]}"/>${rows.collect { r -> r * 2 }}',
        ]
    }

    void 'every operator the class writer emits is reported against a receiver of no known type'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'the writer would emit remainder(), leftShift() and the rest straight into the class'
        GroovyPageTemplate template = compile(engine, UNTYPED + body)

        then: 'the page is told what to do about it, rather than being shown the method the writer wanted'
        template.metaInfo.compilationException != null
        template.metaInfo.compilationException.message.contains('is not known here')
        !template.metaInfo.compilationException.message.contains('Cannot access method')

        where:
        body << ['${n % 2}', '<% n %= 2 %>', '${l << 1}', '<% l <<= 1 %>', '${n >> 1}', '${n >>> 1}',
                 '${n & 1}', '${n | 1}', '${n ^ 1}', '<% n **= 2 %>', '${n <=> 2}', '${l[0]}', '${n + 1}']
    }

    void 'the report for a spaceship comes before the failure it does not prevent'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when:
        GroovyPageTemplate template = compile(engine, UNTYPED + '${n <=> 2}')
        String message = template.metaInfo.compilationException.message

        then: 'the page is told about the receiver'
        message.contains('is not known here')

        and: 'before the transformer that reads it fails, where it still does, as it did until GROOVY-12560'
        int failure = message.indexOf('General error during canonicalization')
        failure == -1 || message.indexOf('is not known here') < failure
    }

    void 'the same operators are left alone once the receiver has a type'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'which is what puts the cause on the receiver rather than on the operator'
        GroovyPageTemplate template = compile(engine, TYPED + body)

        then:
        template.metaInfo.compilationException == null

        where:
        body << ['${n % 2}', '<% n %= 2 %>', '${l << 1}', '<% l <<= 1 %>', '${n >> 1}', '${n >>> 1}',
                 '${n & 1}', '${n | 1}', '${n ^ 1}', '${n <=> 2}', '${l[0]}', '${n + 1}']
    }

    void 'an operator on a name the page never declared is reported, not crashed on'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'a subscript is written into the class rather than left to a call site'
        GroovyPageTemplate template = compile(engine, source)

        then: 'an error a page can act on, rather than a GroovyBugError out of the class writer'
        template.metaInfo.compilationException != null
        !template.metaInfo.compilationException.message.contains('BUG!')

        where:
        source << [
                '<g:set var="rows" value="${[1,2]}"/>${rows[0]}',
                '<g:set var="i" value="${1}"/>${i + 1}',
        ]
    }

    void 'a typed variable a page declares is rendered, not just compiled'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'the value is converted to the declared type rather than required to already be it'
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException == null
        render(template) == expected

        where:
        source                                                              || expected
        '<g:def type="int" var="n" value="${2}"/>${n + 1}'                   || '3'
        '<g:def type="long" var="n" value="${2L}"/>${n + 1}'                 || '3'
        '<g:def type="boolean" var="b" value="${true}"/>${b}'                || 'true'
        '<g:def type="double" var="d" value="${1.5d}"/>${d}'                 || '1.5'
        '<g:def type="List" var="l" value="${[1, 2]}"/>${l.size()}'          || '2'
        '<g:def type="String" var="s" value="${123.toString()}"/>${s.reverse()}' || '321'
        '<g:def type="long" var="n" value="${2}"/>${n + 1}'                  || '3'
        '<g:def type="double" var="d" value="${2}"/>${d}'                    || '2.0'
        '<g:def type="String" var="s" value="Total: ${1 + 1}"/>${s}'         || 'Total: 2'
        '<g:def type="String" var="s" value="${1 + 1} and ${2 + 2}"/>${s}'   || '2 and 4'
        '<g:def type="int" var="a" value="${5}"/><g:def type="int" var="b" value="${a}"/>${b}' || '5'
        '<g:def type="String" var="s" value="a ${[1].collect { \"x$it\" }} b"/>${s}'   || 'a [x1] b'
        '<g:def var="s" value="cost: \\${1}"/>${s}'                          || 'cost: ${1}'
    }

    void 'a set tag given a type compiles the variable rather than looking it up'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'the variable is declared, so an operator can be applied to it'
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException == null

        where:
        source << [
                '<g:set type="int" var="n" value="${2}"/>${n + 1}',
                '<g:set type="String" var="s" value="${123.toString()}"/>${s.reverse()}',
                '<g:set type="List" var="l" value="${[1, 2]}"/>${l[0]}',
                '<g:set type="long" var="n" value="${2}"/>${n + 1}',
                '<g:set type="double" var="d" value="${2}"/>${d + 1}',
                '<g:set type="String" var="s" value="Total: ${1 + 1}"/>${s.reverse()}',
        ]
    }

    void 'a type is what lets an operator be applied to what a set introduced'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'untyped, the name resolves but nothing knows what it holds'
        GroovyPageTemplate untyped = compile(engine, '<g:set var="n" value="${2}"/>${n + 1}')
        GroovyPageTemplate typed = compile(engine, '<g:set type="int" var="n" value="${2}"/>${n + 1}')

        then:
        untyped.metaInfo.compilationException.message.contains('is not known here')
        typed.metaInfo.compilationException == null
    }

    void 'a type is rejected where there is no value to declare the variable from'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when:
        compile(engine, '<g:set type="int" var="n">body</g:set>${n}')

        then:
        Exception e = thrown()
        e.message.contains('can only be given a [type] together with a [value]')
    }

    void 'a tag attribute holding a comparison does not hide the name the tag introduces'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)

        when: 'the > inside the value is part of the value, not the end of the tag'
        GroovyPageTemplate template = compile(engine, '<g:set value="${1 > 0}" var="flag"/>${flag}')

        then:
        template.metaInfo.compilationException == null
    }

    void 'a string literal in a tag attribute does not hide the name the tag introduces'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor(
                'grails.views.gsp.compileStatic': true,
                'grails.views.gsp.compileStaticConfig.strict': true)

        when: 'the quotes and braces inside the literal belong to the value, and var is read after it'
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException == null

        where:
        source << [
                """<g:set value="\${null ?: '''it's fine'''}" var="total"/>\${total}""",
                """<g:set value="\${null ?: \"\"\"say "hi" now\"\"\"}" var="total"/>\${total}""",
                """<g:set value="\${'}{'}" var="total"/>\${total}""",
        ]
    }

    void 'every operator on a value of no known type is reported, not only the first'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'neither receiver is a plain name, so neither describes itself distinctly'
        GroovyPageTemplate template = compile(engine,
                '<g:set type="Map" var="m" value="${[a: 1, b: 2]}"/>${m.a + 1}${m.b + 1}')

        then:
        template.metaInfo.compilationException.message.count('cannot be applied to it') == 2
    }

    void 'a name given a type twice is declared once and assigned again'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'which is what the untyped tag does, and what a page writing it twice means'
        GroovyPageTemplate template = compile(engine,
                '<g:set type="int" var="n" value="${1}"/><g:set type="int" var="n" value="${2}"/>${n}')

        then:
        template.metaInfo.compilationException == null
    }

    void 'a name given a type in two sibling blocks is declared in each'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'neither block encloses the other, so the first declaration is not in scope in the second'
        GroovyPageTemplate template = compile(engine, source)

        then:
        template.metaInfo.compilationException == null

        where:
        source << [
                '<g:if test="${true}"><g:set type="int" var="n" value="${1}"/>${n + 1}</g:if>' +
                        '<g:else><g:set type="int" var="n" value="${2}"/>${n + 1}</g:else>',
                '<g:if test="${true}"><g:set type="int" var="n" value="${1}"/>${n + 1}</g:if>' +
                        '<g:set type="int" var="n" value="${2}"/>${n + 1}',
                '<g:each in="${[1, 2]}" var="i"><g:set type="int" var="n" value="${1}"/>${n}</g:each>' +
                        '<g:set type="int" var="n" value="${2}"/>${n + 1}',
        ]
    }

    void 'a name given a type inside a block an earlier one encloses assigns to it'() {
        given:
        GroovyPagesTemplateEngine engine = engineFor('grails.views.gsp.compileStatic': true)

        when: 'the enclosing declaration is in scope, so declaring again would not compile'
        GroovyPageTemplate template = compile(engine,
                '<g:set type="int" var="n" value="${1}"/><g:if test="${true}">' +
                        '<g:set type="int" var="n" value="${2}"/>${n + 1}</g:if>')

        then:
        template.metaInfo.compilationException == null
    }

    private static GroovyPagesTemplateEngine engineFor(Map<String, Object> configValues) {
        GenericApplicationContext context = new GenericApplicationContext().tap {
            beanFactory.registerSingleton(GrailsApplication.APPLICATION_ID,
                    grailsApplicationWith(new PropertySourcesConfig(configValues)))
            refresh()
        }
        GroovyPagesTemplateEngine engine = new GroovyPagesTemplateEngine()
        engine.applicationContext = context
        engine.afterPropertiesSet()
        TagLibraryLookup tagLibraryLookup = new TagLibraryLookup() {
            @Override
            protected void putTagLib(Map<String, Object> tags, String name, GrailsTagLibClass taglib) {
                tags.put(name, taglib.newInstance())
            }
        }
        tagLibraryLookup.registerTagLib(new DefaultGrailsTagLibClass(ConfigSampleTagLib))
        engine.tagLibraryLookup = tagLibraryLookup
        engine
    }

    private static GrailsApplication grailsApplicationWith(Config config) {
        [getMainContext: { -> null },
         getConfig: { -> config },
         getFlatConfig: { -> config.flatten() },
         getArtefacts: { String artefactType -> [] as GrailsClass[] },
         getArtefactByLogicalPropertyName: { String type, String logicalName -> null }] as GrailsApplication
    }

    private static GroovyPageTemplate compile(GroovyPagesTemplateEngine engine, String source) {
        engine.createTemplate(source, "template${source.hashCode()}") as GroovyPageTemplate
    }

    private static String render(GroovyPageTemplate template, Map model = [:]) {
        StringWriter output = new StringWriter()
        template.make(model).writeTo(new PrintWriter(output, true))
        output.toString()
    }
}

class ConfigSampleTagLib {

    static returnObjectForTags = ['message', 'link']

    Closure message = { attrs ->
        "Hello ${attrs.code}"
    }

    Closure link = { attrs, body ->
        "<a href=\"/${attrs.action}\">${body()}</a>"
    }
}
