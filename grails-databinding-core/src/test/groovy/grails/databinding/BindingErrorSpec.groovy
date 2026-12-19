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
package grails.databinding

import grails.databinding.SimpleDataBinder;
import grails.databinding.SimpleMapDataBindingSource;
import grails.databinding.errors.BindingError;
import grails.databinding.events.DataBindingListenerAdapter;
import spock.lang.Specification

class BindingErrorSpec extends Specification {

    void 'Test conversion error'() {
        given:
        def binder = new SimpleDataBinder()
        def box = new Box()
        def listener = new BoxBindingListener()

        when:
        binder.bind box, new SimpleMapDataBindingSource([width: 42, height: 'nine']), listener

        then:
        box.width == 42
        box.height == null
        listener.bindingErrors.size() == 1
        listener.bindingErrors[0].rejectedValue == 'nine'
        listener.bindingErrors[0].propertyName == 'height'
    }

    void 'Test conversion error on indexed #kind property reports error and continues binding subsequent properties'() {
        given:
        def binder = new SimpleDataBinder()
        def box = new Box()
        def listener = new BoxBindingListener()

        when:
        binder.bind box, new SimpleMapDataBindingSource([(indexedProp): badValue, width: '42']), listener

        then:
        box.width == 42
        listener.bindingErrors.size() == 1
        listener.bindingErrors[0].propertyName == indexedProp
        listener.bindingErrors[0].rejectedValue == badValue

        where:
        kind    | indexedProp      | badValue
        'array' | 'arrayValues[0]' | '3000000000'
        'list'  | 'listValues[0]'  | '3000000000'
        'map'   | 'mapValues[a]'   | '3000000000'
    }

    void 'Test conversion error on quoted map key reports canonical indexed property name'() {
        given:
        def binder = new SimpleDataBinder()
        def box = new Box()
        def listener = new BoxBindingListener()

        when:
        binder.bind box, new SimpleMapDataBindingSource(["mapValues['a']": '3000000000', height: '4']), listener

        then:
        box.height == 4
        listener.bindingErrors.size() == 1
        listener.bindingErrors[0].propertyName == 'mapValues[a]'
        listener.bindingErrors[0].rejectedValue == '3000000000'
    }

    void 'Test conversion error on indexed #kind property throws when no listener is supplied'() {
        given:
        def binder = new SimpleDataBinder()
        def box = new Box()

        when:
        binder.bind box, new SimpleMapDataBindingSource([(indexedProp): badValue])

        then:
        thrown(NumberFormatException)

        where:
        kind    | indexedProp      | badValue
        'array' | 'arrayValues[0]' | '3000000000'
        'list'  | 'listValues[0]'  | '3000000000'
        'map'   | 'mapValues[a]'   | '3000000000'
    }
}

class BoxBindingListener extends DataBindingListenerAdapter {

    def bindingErrors = []

    void bindingError(BindingError error, errors) {
        bindingErrors << error
    }
}

class Box {
    Integer width
    Integer height
    Integer[] arrayValues
    List<Integer> listValues
    Map<String, Integer> mapValues
}
