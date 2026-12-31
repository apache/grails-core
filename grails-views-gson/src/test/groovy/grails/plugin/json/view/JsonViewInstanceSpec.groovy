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
package grails.plugin.json.view

import java.lang.management.ManagementFactory
import java.lang.reflect.Field
import java.lang.reflect.Modifier

import com.sun.management.ThreadMXBean

import groovy.text.Template
import groovy.transform.CompileStatic

import spock.lang.Requires
import spock.lang.Specification

import grails.plugin.json.builder.JsonOutput
import grails.plugin.json.view.api.GrailsJsonViewHelper
import grails.plugin.json.view.api.JsonView
import grails.plugin.json.view.api.internal.DefaultGrailsJsonViewHelper
import grails.plugin.json.view.api.internal.DefaultJsonViewHelper
import grails.views.api.GrailsView
import grails.views.json.test.JsonViewUnitTest

/**
 * Each render makes a new view, which creates only what its template uses.
 */
class JsonViewInstanceSpec extends Specification implements JsonViewUnitTest {

    private static final String NUMBERS = '''
        model {
            Iterable<Map> rows
        }
        json rows, { Map row ->
            id row.get('id')
            total row.get('total')
        }
    '''

    void 'a view returns the same helpers each time they are used'() {
        given:
        JsonView view = (JsonView) templateEngine.createTemplate('json(1)').make()

        expect:
        view.g != null
        view.g.is(view.g)
        view.hal.is(view.hal)
        view.jsonapi.is(view.jsonapi)
        view.tmpl.is(view.tmpl)
        view.parentData.is(view.parentData)

        and: 'the helpers build on the helper of the view'
        view.tmpl.jsonViewHelper.is(view.g)
    }

    void 'views of one template share neither helpers nor state'() {
        given:
        Template template = templateEngine.createTemplate('json(1)')
        JsonView first = (JsonView) template.make()
        JsonView second = (JsonView) template.make()

        expect:
        !first.g.is(second.g)
        !first.hal.is(second.hal)
        !first.jsonapi.is(second.jsonapi)
        !first.tmpl.is(second.tmpl)
        !first.parentData.is(second.parentData)
    }

    void 'a helper that is set on a view replaces the default one'() {
        given:
        Template template = templateEngine.createTemplate('json(1)')
        JsonView view = (JsonView) template.make()
        JsonView other = (JsonView) template.make()

        when:
        view.hal = other.hal
        view.jsonapi = other.jsonapi
        view.tmpl = other.tmpl

        then:
        view.hal.is(other.hal)
        view.jsonapi.is(other.jsonapi)
        view.tmpl.is(other.tmpl)
    }

    void 'a view can override its helper with one that uses the other helpers'() {
        given:
        JsonView view = new HelperOverridingView()

        expect:
        view.g != null
        view.g.is(view.tmpl.jsonViewHelper)
        view.g.is(view.hal.viewHelper)
        view.g.is(view.jsonapi.viewHelper)
    }

    void 'a view that overrides its helper still builds its other helpers on the default one'() {
        given:
        GrailsJsonViewHelper custom = Stub(GrailsJsonViewHelper)
        JsonView view = new HelperReplacingView(replacement: custom)

        expect:
        view.g.is(custom)
        view.tmpl.jsonViewHelper instanceof DefaultGrailsJsonViewHelper
        view.hal.viewHelper.is(view.tmpl.jsonViewHelper)
        view.jsonapi.viewHelper.is(view.tmpl.jsonViewHelper)
    }

    void 'the #name helper stays null once it is set to null, #state'() {
        given:
        JsonView view = (JsonView) templateEngine.createTemplate('json(1)').make()
        if (used) {
            assert view[name] != null
        }

        when:
        view[name] = null

        then:
        view[name] == null
        view[name] == null

        and: 'the other helpers are not affected'
        view.g != null
        (['hal', 'jsonapi', 'tmpl'] - name).every { view[it] != null }

        where:
        [name, used] << [['hal', 'jsonapi', 'tmpl'], [false, true]].combinations()
        state = used ? 'after it was used' : 'before it is used'
    }

    void 'the default excludes and includes of #support can be changed for a single view'() {
        given:
        Template template = templateEngine.createTemplate('json(1)')
        JsonView first = (JsonView) template.make()
        JsonView second = (JsonView) template.make()
        List<String> defaults = DefaultJsonViewHelper[constant] as List<String>
        List<String> unchanged = new ArrayList<>(defaults)

        expect:
        first.g[support].is(first.g[support])
        first.g[support].defaultIncludes == null
        first.g[support].defaultExcludes == defaults

        when:
        first.g[support].defaultExcludes = ['name']
        first.g[support].defaultIncludes = ['title']

        then:
        first.g[support].defaultExcludes == ['name']
        first.g[support].defaultIncludes == ['title']
        second.g[support].defaultExcludes == defaults
        second.g[support].defaultIncludes == null

        when: 'the list itself is changed'
        second.g[support].defaultExcludes.add('name')

        then:
        ((JsonView) template.make()).g[support].defaultExcludes == unchanged
        defaults == unchanged

        when:
        second.g[support] = null

        then:
        second.g[support] == null

        where:
        support                             | constant
        'simpleIncludeExcludeSupport'       | 'DEFAULT_EXCLUDES'
        'validateableIncludeExcludeSupport' | 'DEFAULT_VALIDATEABLE_EXCLUDES'
        'includeExcludeSupport'             | 'DEFAULT_GORM_EXCLUDES'
    }

    void 'the default excludes that a template changes apply to that template only'() {
        given:
        String model = '''
            import grails.plugin.json.view.JsonViewInstanceSpec.Person
            import grails.plugin.json.view.api.internal.DefaultGrailsJsonViewHelper
            model {
                Person person
            }
        '''
        Template customized = templateEngine.createTemplate(model + '''
            ((DefaultGrailsJsonViewHelper) g).simpleIncludeExcludeSupport.defaultExcludes = ['name', 'metaClass']
            json g.render(person)
        ''')
        Template plain = templateEngine.createTemplate(model + 'json g.render(person)')
        Map binding = [person: new Person(name: 'Ada', title: 'Countess')]

        expect:
        text(customized, binding) == '{"title":"Countess"}'
        text(plain, binding) == '{"name":"Ada","title":"Countess"}'
    }

    void 'changing the writable for null of one view does not change that of another'() {
        given:
        Template template = templateEngine.createTemplate('json(1)')
        JsonView first = (JsonView) template.make()
        JsonView second = (JsonView) template.make()
        JsonOutput.JsonWritable changed = first.jsonapi.render(null)
        ExpandoMetaClass metaClass = new ExpandoMetaClass(changed.getClass(), false, true)
        metaClass.leaked = { -> true }
        metaClass.initialize()

        when:
        changed.setFirst(false)
        changed.setInline(true)
        ((GroovyObject) changed).setMetaClass(metaClass)
        JsonOutput.JsonWritable other = second.jsonapi.render(null)

        then:
        changed.leaked()
        first.jsonapi.render(null).is(changed)
        !other.is(changed)
        other.@first
        !other.@inline
        !((GroovyObject) other).metaClass.is(metaClass)
        other.toString() == 'null'

        when:
        other.leaked()

        then:
        thrown(MissingMethodException)
    }

    void 'a subclass of the helper can add types that are written as strings, for itself only'() {
        given:
        GrailsView view = (GrailsView) templateEngine.createTemplate('json(1)').make()
        StringTypesHelper first = new StringTypesHelper(view)
        StringTypesHelper second = new StringTypesHelper(view)

        when:
        first.addStringType(Person)

        then:
        first.isStringType(Person)
        !second.isStringType(Person)
        !view.g.isStringType(Person)
    }

    void 'the #name field of the helper is a protected instance field that subclasses were compiled against'() {
        given:
        Field field = DefaultJsonViewHelper.getDeclaredField(name)

        expect:
        field.type == type
        field.modifiers == (Modifier.PROTECTED | Modifier.FINAL)

        where:
        name              | type
        'NULL_OUTPUT'     | JsonOutput.JsonWritable
        'TO_STRING_TYPES' | Set
    }

    void 'a subclass of the helper reads its own writable for null from the field'() {
        given:
        GrailsView view = (GrailsView) templateEngine.createTemplate('json(1)').make()
        StringTypesHelper first = new StringTypesHelper(view)

        expect:
        first.nullOutput().toString() == 'null'
        first.nullOutput().is(first.nullOutput())
        !first.nullOutput().is(new StringTypesHelper(view).nullOutput())
    }

    void 'the JsonView trait requires no other fields or accessors of the classes that were compiled against it'() {
        given:
        Class<?> fields = JsonView.classLoader.loadClass(JsonView.name + '$Trait$FieldHelper')
        String prefix = 'grails_plugin_json_view_api_JsonView__'
        Map<String, String> properties = [
                generator: 'JsonGenerator', jsonApiIdRenderStrategy: 'JsonApiIdRenderStrategy', json: 'StreamingJsonBuilder',
                parentData: 'Collection', hal: 'HalViewHelper', jsonapi: 'JsonApiViewHelper', tmpl: 'TemplateRenderer'
        ]

        expect:
        signatures(JsonView).findAll { !it.contains(' json(') } == (properties.collectMany { name, type ->
            ["$type get${name.capitalize()}()".toString(), "void set${name.capitalize()}($type)".toString()]
        } + ['GrailsJsonViewHelper getG()', 'void inherits(Map)']) as Set
        signatures(fields) == (properties + [viewHelper: 'GrailsJsonViewHelper']).collectMany { name, type ->
            ["$type $prefix$name\$get()".toString(), "$type $prefix$name\$set($type)".toString()]
        } as Set
    }

    void 'a template renders each model it is given'() {
        given:
        Template template = templateEngine.createTemplate('''
            model {
                String name = 'none'
                Integer count
            }
            json {
                name name
                count count
            }
        ''')

        expect:
        text(template, [name: 'Ada', count: 42]) == '{"name":"Ada","count":42}'
        text(template, [name: 'Bob']) == '{"name":"Bob","count":null}'
        text(template, [count: 1]) == '{"name":"none","count":1}'
        text(template, [:]) == '{"name":"none","count":null}'
    }

    void 'inline rendering writes numbers of every type'() {
        when:
        def result = render('''
            import grails.plugin.json.view.JsonViewInstanceSpec.Totals
            model {
                Totals totals
            }
            json {
                g.inline(totals)
            }
        ''', [totals: new Totals(amount: 1.50, count: 7, ratio: 0.5d, total: 9_000_000_000L)])

        then:
        result.json == [amount: 1.50, count: 7, ratio: 0.5, total: 9_000_000_000L]
        result.jsonText.contains('"amount":1.50')
    }

    @Requires({
        def bean = ManagementFactory.threadMXBean
        bean instanceof ThreadMXBean && bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled()
    })
    void 'writing numbers does not allocate a cache for each of them'() {
        given: 'a view that writes 100 numbers'
        Template template = templateEngine.createTemplate(NUMBERS)
        Map model = [rows: (1..50).collect { [id: it, total: it * 10L] }]
        200.times { text(template, model) }
        ThreadMXBean threads = (ThreadMXBean) ManagementFactory.threadMXBean
        long thread = Thread.currentThread().threadId()

        when:
        long before = threads.getThreadAllocatedBytes(thread)
        100.times { text(template, model) }
        long perRender = (threads.getThreadAllocatedBytes(thread) - before).intdiv(100)

        then: 'measured, and far below the 5 MB that a cache of 50 KB for each number takes'
        perRender > 0
        perRender < 500_000
    }

    private static Set<String> signatures(Class<?> type) {
        type.declaredMethods.findAll { Modifier.isAbstract(it.modifiers) && !it.bridge }.collect {
            "$it.returnType.simpleName $it.name(${it.parameterTypes*.simpleName.join(', ')})".toString()
        } as Set
    }

    private static String text(Template template, Map model) {
        StringWriter writer = new StringWriter()
        template.make(model).writeTo(writer)
        writer.toString()
    }

    static class HelperOverridingView extends JsonViewWritableScript {

        @Override
        GrailsJsonViewHelper getG() {
            getTmpl().jsonViewHelper
        }

        @Override
        Object run() {
            null
        }
    }

    static class HelperReplacingView extends JsonViewWritableScript {

        GrailsJsonViewHelper replacement

        @Override
        GrailsJsonViewHelper getG() {
            replacement
        }

        @Override
        Object run() {
            null
        }
    }

    @CompileStatic
    static class StringTypesHelper extends DefaultJsonViewHelper {

        StringTypesHelper(GrailsView view) {
            super(view)
        }

        void addStringType(Class<?> type) {
            TO_STRING_TYPES.add(type.name)
        }

        JsonOutput.JsonWritable nullOutput() {
            NULL_OUTPUT
        }
    }

    static class Person {
        String name
        String title
    }

    static class Totals {
        BigDecimal amount
        Integer count
        Double ratio
        Long total
    }
}
