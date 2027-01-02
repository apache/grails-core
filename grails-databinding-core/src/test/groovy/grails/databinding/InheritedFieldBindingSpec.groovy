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

import spock.lang.Specification

/**
 * Pins which field the binder reads for a property: the field the class itself declares, else the one the nearest
 * superclass declares, for its {@link BindUsing} and {@link BindInitializer} annotations and for the type of the
 * elements of a collection.
 */
class InheritedFieldBindingSpec extends Specification {

    void 'a property a class inherits from two levels up is bound with the annotations of its field'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new IfbGrandchild()

        when:
        binder.bind(obj, new SimpleMapDataBindingSource([name: 'v-name', items: [[label: 'v-label']], holder: [label: 'v-held']]))

        then:
        obj.name == 'V-NAME'
        obj.items*.getClass() == [IfbItem]
        obj.items*.label == ['v-label']
        obj.holder.label == 'v-held'
        obj.holder.initialized
    }

    void 'a field a subclass declares with the name of a field of its superclass is the one read'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new IfbShadowing()

        when:
        binder.bind(obj, new SimpleMapDataBindingSource([name: 'v-name']))

        then:
        obj.name == 'shadowed v-name'
    }

    void 'a property no class of the hierarchy declares a field for is bound without one'() {
        given:
        def binder = new SimpleDataBinder()
        def obj = new IfbAccessorOnly()

        when:
        binder.bind(obj, new SimpleMapDataBindingSource([derived: 'v-derived']))

        then:
        obj.stored == 'v-derived'
    }
}

class IfbBase {
    @BindUsing({ obj, source -> source['name']?.toUpperCase() })
    String name

    List<IfbItem> items

    @BindInitializer({ obj -> new IfbHolder(initialized: true) })
    IfbHolder holder
}

class IfbChild extends IfbBase {
}

class IfbGrandchild extends IfbChild {
}

class IfbShadowing extends IfbBase {
    @BindUsing({ obj, source -> "shadowed ${source['name']}".toString() })
    private String name

    String getName() {
        name
    }

    void setName(String name) {
        this.name = name
    }
}

class IfbAccessorOnly {
    String stored

    void setDerived(String value) {
        stored = value
    }

    String getDerived() {
        stored
    }
}

class IfbItem {
    String label
}

class IfbHolder {
    String label
    boolean initialized
}
