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
package grails.views

import java.lang.reflect.Modifier

import spock.lang.Specification

import grails.views.api.GrailsView
import grails.views.api.HttpView
import grails.views.api.http.Parameters
import grails.views.api.internal.EmptyParameters

class WritableScriptTemplateSpec extends Specification {

    void 'each call to make returns a new view with its own model'() {
        given:
        GrailsViewTemplate template = new GrailsViewTemplate(GreetingView)

        when:
        Writable first = template.make(name: 'Ada', count: 1)
        Writable second = template.make(name: 'Bob')
        Writable third = template.make()

        then:
        !first.is(second)
        text(first) == 'Ada:1'
        text(second) == 'Bob:null'
        text(third) == 'null:null'
        first.viewTemplate.is(template)
        first.binding.variables == [name: 'Ada', count: 1]
    }

    void 'a model value of another type is rejected'() {
        when:
        new GrailsViewTemplate(GreetingView).make(name: 42)

        then:
        IllegalArgumentException e = thrown()
        e.message == 'Model variable [name] with value [42] of type [java.lang.Integer] is not of the correct type [java.lang.String]'
    }

    void 'a template of a class without a default constructor can be created, and fails when it is made'() {
        given:
        GrailsViewTemplate template = new GrailsViewTemplate(NoDefaultConstructorView)

        when:
        template.make()

        then:
        thrown(NoSuchMethodException)
    }

    void 'a view has empty parameters until the request sets others, and one view helper'() {
        given:
        GrailsView view = (GrailsView) new GrailsViewTemplate(GreetingView).make()

        expect:
        view.params.isEmpty()
        view.params.get('id') == null
        view.g != null
        view.g.is(view.g)
        view.g.message(default: 'Hello') == 'Hello'
    }

    void 'the meta class of the empty parameters of one view does not affect another view'() {
        given:
        GrailsViewTemplate template = new GrailsViewTemplate(GreetingView)
        GrailsView first = (GrailsView) template.make()
        GrailsView second = (GrailsView) template.make()
        ExpandoMetaClass metaClass = new ExpandoMetaClass(EmptyParameters, false, true)
        metaClass.get = { String name -> 'leaked' }
        metaClass.initialize()

        when:
        ((GroovyObject) first.getParams()).setMetaClass(metaClass)

        then:
        first.getParams().is(first.getParams())
        first.getParams().get('id') == 'leaked'
        !second.getParams().is(first.getParams())
        second.getParams().get('id') == null
    }

    void 'the parameters that are set on a view are returned, even if they are null'() {
        given:
        GrailsView view = (GrailsView) new GrailsViewTemplate(GreetingView).make()
        Parameters parameters = new EmptyParameters()

        when:
        view.setParams(parameters)

        then:
        view.getParams().is(parameters)

        when:
        view.setParams(null)

        then:
        view.getParams() == null

        when: 'null is set before the parameters are used'
        GrailsView unused = (GrailsView) new GrailsViewTemplate(GreetingView).make()
        unused.setParams(null)

        then:
        unused.getParams() == null
    }

    void 'the HttpView trait requires no other methods of the classes that were compiled against it'() {
        given:
        Class<?> fields = HttpView.classLoader.loadClass(HttpView.name + '$Trait$FieldHelper')
        String prefix = 'grails_views_api_HttpView__'

        expect:
        signatures(HttpView) == [
                'Request getPage()',
                'Request getRequest()', 'void setRequest(Request)',
                'Response getResponse()', 'void setResponse(Response)',
                'Parameters getParams()', 'void setParams(Parameters)'
        ] as Set
        signatures(fields) == [request: 'Request', response: 'Response', params: 'Parameters'].collectMany { name, type ->
            ["$type $prefix$name\$get()".toString(), "$type $prefix$name\$set($type)".toString()]
        } as Set
    }

    private static Set<String> signatures(Class<?> type) {
        type.declaredMethods.findAll { Modifier.isAbstract(it.modifiers) }.collect {
            "$it.returnType.simpleName $it.name(${it.parameterTypes*.simpleName.join(', ')})".toString()
        } as Set
    }

    private static String text(Writable writable) {
        StringWriter writer = new StringWriter()
        writable.writeTo(writer)
        writer.toString()
    }

    static class GreetingView extends AbstractWritableScript {

        public static final Map<String, Class> MODEL_TYPES = [name: String, count: Integer]

        String name
        private Integer countValue

        void setCount(Integer count) {
            this.countValue = count
        }

        @Override
        Writer doWrite(Writer writer) {
            writer.write("$name:$countValue".toString())
            writer
        }

        @Override
        Object run() {
            null
        }
    }

    static class NoDefaultConstructorView extends GreetingView {

        NoDefaultConstructorView(String name) {
            this.name = name
        }
    }
}
