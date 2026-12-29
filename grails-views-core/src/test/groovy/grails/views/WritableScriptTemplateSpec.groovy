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

import spock.lang.Specification

import grails.views.api.GrailsView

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
