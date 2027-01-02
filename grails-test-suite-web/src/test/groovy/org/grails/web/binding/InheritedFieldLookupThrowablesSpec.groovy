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
package org.grails.web.binding

import spock.lang.Specification

import grails.databinding.BindInitializer
import grails.databinding.BindUsing
import grails.databinding.SimpleDataBinder
import grails.databinding.SimpleMapDataBindingSource
import grails.web.databinding.DataBindingUtils
import org.apache.grails.core.testing.support.ConstructedThrowables

/**
 * Pins that binding a property a class inherits looks up the field that declares it without throwing: the binder
 * reads the field of each property it binds, for its {@link BindUsing} or {@link BindInitializer} annotation and for
 * the type of the elements of a collection, and a lookup of a field of a superclass threw a
 * {@link NoSuchFieldException} for each class below the one that declares it, on every bind.
 */
class InheritedFieldLookupThrowablesSpec extends Specification {

    void 'binding properties a class inherits throws no NoSuchFieldException'() {
        given:
        def binder = new SimpleDataBinder()
        def source = [name: 'v-name', code: 'v-code', items: [[label: 'v-label']]]
        binder.bind(new IflGrandchild(), new SimpleMapDataBindingSource(source))

        when:
        def target = new IflGrandchild()
        ConstructedThrowables thrown = ConstructedThrowables.during {
            binder.bind(target, new SimpleMapDataBindingSource(source))
        }

        then:
        target.name == 'v-name'
        target.code == 'V-CODE'
        target.items*.label == ['v-label']
        thrown.count(NoSuchFieldException) == 0
    }

    void 'binding a domain-like class through the utilities throws no NoSuchFieldException for its inherited properties'() {
        given:
        def source = [name: 'v-name', code: 'v-code']
        DataBindingUtils.bindObjectToInstance(new IflGrandchild(), source)

        when:
        def target = new IflGrandchild()
        ConstructedThrowables thrown = ConstructedThrowables.during {
            DataBindingUtils.bindObjectToInstance(target, source)
        }

        then:
        target.name == 'v-name'
        target.code == 'V-CODE'
        thrown.count(NoSuchFieldException) == 0
    }
}

class IflBase {
    String name

    @BindUsing({ obj, source -> source['code']?.toUpperCase() })
    String code

    List<IflItem> items
}

class IflChild extends IflBase {
    String other
}

class IflGrandchild extends IflChild {
    String more
}

class IflItem {
    String label
}
