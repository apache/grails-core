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
package grails.validation

import org.springframework.context.support.StaticMessageSource
import spock.lang.Specification

import grails.gorm.validation.DefaultConstrainedProperty
import org.grails.datastore.gorm.validation.constraints.registry.DefaultConstraintRegistry

class ConstrainedDelegateSpec extends Specification {

    void 'getInList asks the property once'() {
        given:
        def property = new CountingConstrainedProperty()

        when:
        def inList = new ConstrainedDelegate(property).inList

        then:
        inList == [1]
        property.calls == 1
    }

    void 'getInList of a shared property returns a list that the caller can change'() {
        given:
        def property = new DefaultConstrainedProperty(DelegatedThing, 'name', String, new DefaultConstraintRegistry(new StaticMessageSource()))
        property.applyConstraint('inList', ['a'])
        def delegate = ConstrainedDelegate.copyOnWrite(property)

        when:
        delegate.inList << 'b'

        then:
        delegate.inList == ['a', 'b']
        property.inList == ['a']
    }

    void 'getInList of a shared property without a list returns null'() {
        given:
        def property = new DefaultConstrainedProperty(DelegatedThing, 'name', String, new DefaultConstraintRegistry(new StaticMessageSource()))

        expect:
        ConstrainedDelegate.copyOnWrite(property).inList == null
    }
}

class DelegatedThing {
    String name
}

class CountingConstrainedProperty extends DefaultConstrainedProperty {

    int calls

    CountingConstrainedProperty() {
        super(DelegatedThing, 'name', String, new DefaultConstraintRegistry(new StaticMessageSource()))
    }

    @Override
    List getInList() {
        [++calls]
    }
}
