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

import java.time.LocalDate

import spock.lang.Issue
import spock.lang.Specification

import grails.databinding.converters.ValueConverter

class BindUsingSpec extends Specification {

    void 'Test BindUsing for specific property'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new ClassWithBindUsingOnProperty()

        when:
        binder.bind(obj, new SimpleMapDataBindingSource([name: 'Jeff Was Here']))

        then:
        'JEFF WAS HERE' == obj.name
    }

    @Issue('GRAILS-11048')
    void 'Test inheriting a property marked with BindUsing'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new SubclassOfClassWithBindUsingOnProperty()

        when:
        binder.bind(obj, new SimpleMapDataBindingSource([name: 'Jeff Was Here']))

        then:
        'JEFF WAS HERE' == obj.name
    }

    void 'Test BindUsing on the class'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new ClassWithBindUsing()

        when:
        binder.bind(obj, new SimpleMapDataBindingSource([doubleIt: 9, tripleIt: 20, leaveIt: 30]))

        then:
        obj.doubleIt == 18
        obj.tripleIt == 60
        obj.leaveIt == 30

        when: 'a second target is bound by the same binder'
        def other = new ClassWithBindUsing()
        binder.bind(other, new SimpleMapDataBindingSource(doubleIt: 4, tripleIt: 5))

        then:
        other.doubleIt == 8
        other.tripleIt == 15
        obj.doubleIt == 18
        obj.tripleIt == 60
    }

    void 'inherited date binding keeps the current target and takes precedence over registered converters'() {
        given:
        def binder = new SimpleDataBinder()
        binder.registerConverter(Stub(ValueConverter) {
            getTargetType() >> LocalDate
            canConvert(_) >> true
            convert(_) >> LocalDate.EPOCH
        })
        def first = new DatedCommand(days: 1)
        def second = new DatedCommand(days: 3)
        def source = new SimpleMapDataBindingSource([start: '2024-02-28', other: '2024-02-28'])

        when:
        binder.bind(first, source)
        binder.bind(second, source)

        then:
        first.start == LocalDate.of(2024, 2, 29)
        second.start == LocalDate.of(2024, 3, 2)
        first.other == LocalDate.EPOCH
        second.other == LocalDate.EPOCH

        when:
        binder.bind(second, new SimpleMapDataBindingSource([start: 'invalid']))

        then:
        second.start == LocalDate.of(2024, 3, 2)
        first.start == LocalDate.of(2024, 2, 29)

        when:
        binder.bind(first, new SimpleMapDataBindingSource([start: null]))

        then:
        first.start == null
    }

    static class DatedParent {
        int days

        @BindUsing({ target, source ->
            source['start'] ? LocalDate.parse(source['start']).plusDays(target.days) : null
        })
        LocalDate start
    }

    static class DatedCommand extends DatedParent {
        LocalDate other
    }
}

class ClassWithBindUsingOnProperty {
    @BindUsing({
        obj, source -> source['name']?.toUpperCase()
    })
    String name
}

class SubclassOfClassWithBindUsingOnProperty extends ClassWithBindUsingOnProperty {
}

@BindUsing(MultiplyingBindingHelper)
class ClassWithBindUsing {
    Integer leaveIt
    Integer doubleIt
    Integer tripleIt
}

class MultiplyingBindingHelper implements BindingHelper<Integer> {
    Integer getPropertyValue(Object obj, String propertyName, DataBindingSource source) {
        def value = source[propertyName]
        def convertedValue = value
        switch(propertyName) {
            case 'doubleIt':
                convertedValue = value * 2
                break
            case 'tripleIt':
                convertedValue = value * 3
                break
        }
        convertedValue
    }
}
