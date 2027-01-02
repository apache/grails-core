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
package grails.web.databinding

import spock.lang.Specification
import spock.lang.Unroll

import grails.core.GrailsApplication
import grails.util.Holders
import org.grails.web.databinding.BindingIncludeLists

/**
 * Pins which properties binding leaves out for each shape in which a class can hand binding its constraints, and for
 * each shape of constraint a constraints map can hold, where the Grails validation support is not on the class path
 * and no application is running, so that nothing but the class itself says what it constrains.
 *
 * <p>Each row binds every property of the class through an include list naming all of them, so that only the
 * properties the class constrains {@code bindable: false} are left out, and also describes the lists Grails computes
 * for the class. A class's constraints are found, in this order, through its {@code constraintsMap} property, its
 * {@code getConstraintsMap()} method and its {@code constraints} property, read through its metaclass where the class
 * declares them; what a {@code propertyMissing} or {@code methodMissing} method or a {@code get(String)} method answers
 * is data, so it is not read as the class's constraints. Each value of
 * the map they return is asked for its {@code bindable} constraint through its {@code getMetaConstraintValue} method,
 * then its {@code metaConstraints} map, then the {@code property} it delegates to.</p>
 */
class BindableConstraintShapesSpec extends Specification {

    private GrailsApplication previousApplication

    void setup() {
        previousApplication = Holders.findApplication()
        Holders.setGrailsApplication(null)
        DataBindingUtils.clearBindingCaches()
    }

    void cleanup() {
        Holders.setGrailsApplication(previousApplication)
        DataBindingUtils.clearBindingCaches()
    }

    @Unroll
    void 'the #shape shape leaves out #unbound'() {
        when:
        def target = shape.getDeclaredConstructor().newInstance()
        DataBindingUtils.bindObjectToInstance(target, [name: 'v-name', secret: 'v-secret', note: 'v-note'],
                ['name', 'secret', 'note'], [], null)

        then:
        ['name', 'secret', 'note'].findAll { target."$it" == null } == unbound

        and:
        BindingIncludeLists.bindablePropertyNames(shape) == bindable
        BindingIncludeLists.unbindablePropertyNames(shape) == unbindable

        where:
        shape                       | unbound              | bindable          | unbindable
        ShapePlain                  | []                   | []                | []
        ShapeClosureOnly            | []                   | []                | []
        ShapeStaticMap              | ['secret']           | ['note', 'note_*', 'note.*'] | ['secret']
        ShapeStaticTypedMap         | ['secret']           | ['note']          | ['secret']
        ShapeInstanceMap            | ['secret']           | []                | []
        ShapeConstraintsMapProperty | ['secret']           | []                | []
        ShapeStaticGetter           | ['secret']           | ['note', 'note_*', 'note.*'] | ['secret']
        ShapeInstanceGetter         | ['secret']           | []                | []
        ShapePropertyMissing        | []                   | []                | []
        ShapeMethodMissing          | []                   | []                | []
        ShapeGenericGet             | []                   | []                | []
        ShapeNonMapConstraints      | []                   | []                | []
        ShapeThrowingGetter         | []                   | []                | []
        ShapeMapAndValues           | ['secret', 'note']   | ['name', 'name_*', 'name.*'] | ['secret', 'note']
    }

    @Unroll
    void 'a constraint that is a #type with #description makes the property #outcome'() {
        when:
        ShapeValues.constraints = [secret: value]
        def target = new ShapeValues()
        DataBindingUtils.bindObjectToInstance(target, [name: 'v-name', secret: 'v-secret', note: 'v-note'],
                ['name', 'secret', 'note'], [], null)

        then:
        (target.secret == null) == (outcome == 'unbindable')
        BindingIncludeLists.bindablePropertyNames(ShapeValues) == (outcome == 'bindable' ? ['secret', 'secret_*', 'secret.*'] : [])
        BindingIncludeLists.unbindablePropertyNames(ShapeValues) == (outcome == 'unbindable' ? ['secret'] : [])

        cleanup:
        ShapeValues.constraints = [:]
        DataBindingUtils.clearBindingCaches()

        where:
        value                                                           | description                                   | outcome
        new ShapeMetaValue(value: false)                                | 'getMetaConstraintValue false'                | 'unbindable'
        new ShapeMetaValue(value: true)                                 | 'getMetaConstraintValue true'                 | 'bindable'
        new ShapeMetaValue(value: 'false')                              | 'getMetaConstraintValue "false"'              | 'unconstrained'
        new ShapeMetaValue(value: null, metaConstraints: [bindable: false]) | 'a null getMetaConstraintValue and a map'  | 'unbindable'
        new ShapeMetaMap(metaConstraints: [bindable: false])            | 'a metaConstraints map'                       | 'unbindable'
        new ShapeMetaMap(metaConstraints: [bindable: true])             | 'a metaConstraints map true'                  | 'bindable'
        new ShapeMetaMap(metaConstraints: [:], property: new ShapeMetaValue(value: false)) | 'an empty map before a property' | 'unconstrained'
        new ShapeDelegating(property: new ShapeMetaValue(value: false)) | 'a property that holds it'                    | 'unbindable'
        new ShapeDelegating(property: new ShapeDelegating(property: new ShapeMetaMap(metaConstraints: [bindable: false]))) | 'a chain of properties' | 'unbindable'
        new ShapeSelfDelegating()                                       | 'a property that is itself'                   | 'unconstrained'
        new ShapeThrowingValue(metaConstraints: [bindable: false])      | 'a throwing getMetaConstraintValue'           | 'unbindable'
        [metaConstraints: [bindable: false]]                            | 'a metaConstraints key'                       | 'unbindable'
        [bindable: false]                                               | 'a bindable key'                              | 'unconstrained'
        'bindable: false'                                               | 'no accessors'                                | 'unconstrained'

        type = value.getClass().simpleName
    }
}

class ShapePlain {
    String name
    String secret
    String note
}

class ShapeClosureOnly {
    String name
    String secret
    String note

    static constraints = {
        secret bindable: false
    }
}

class ShapeStaticMap {
    String name
    String secret
    String note

    static Map constraints = [secret: new ShapeMetaValue(value: false), note: new ShapeMetaValue(value: true)]
}

class ShapeStaticTypedMap {
    String name
    String secret
    String note

    static Map constraints = [secret: new ShapeMetaValue(value: false), note: new ShapeTypedValue(value: true, propertyType: String)]
}

class ShapeInstanceMap {
    String name
    String secret
    String note

    Map constraints = [secret: new ShapeMetaValue(value: false)]
}

class ShapeConstraintsMapProperty {
    String name
    String secret
    String note

    Map constraintsMap = [secret: new ShapeMetaValue(value: false)]
}

class ShapeStaticGetter {
    String name
    String secret
    String note

    static Map getConstraintsMap() {
        [secret: new ShapeMetaValue(value: false), note: new ShapeMetaValue(value: true)]
    }
}

class ShapeInstanceGetter {
    String name
    String secret
    String note

    Map getConstraintsMap() {
        [secret: new ShapeMetaValue(value: false)]
    }
}

class ShapePropertyMissing {
    String name
    String secret
    String note

    def propertyMissing(String propertyName) {
        if (propertyName == 'constraints') {
            return [secret: new ShapeMetaValue(value: false)]
        }
        throw new MissingPropertyException(propertyName, ShapePropertyMissing)
    }
}

class ShapeMethodMissing {
    String name
    String secret
    String note

    def methodMissing(String methodName, args) {
        if (methodName == 'getConstraintsMap') {
            return [secret: new ShapeMetaValue(value: false)]
        }
        throw new MissingMethodException(methodName, ShapeMethodMissing, args as Object[])
    }
}

class ShapeGenericGet {
    String name
    String secret
    String note

    Object get(String propertyName) {
        propertyName == 'constraintsMap' ? [secret: new ShapeMetaValue(value: false)] : null
    }
}

class ShapeNonMapConstraints {
    String name
    String secret
    String note

    static List constraints = [new ShapeMetaValue(value: false)]
}

class ShapeThrowingGetter {
    String name
    String secret
    String note

    static Map getConstraintsMap() {
        throw new IllegalStateException('constraints are not available')
    }
}

class ShapeMapAndValues {
    String name
    String secret
    String note

    static Map constraints = [
            name  : new ShapeMetaValue(value: true),
            secret: new ShapeDelegating(property: new ShapeMetaValue(value: false)),
            note  : [metaConstraints: [bindable: false]]
    ]
}

class ShapeValues {
    String name
    String secret
    String note

    static Map constraints = [:]
}

class ShapeMetaValue {
    Object value
    Map metaConstraints

    Object getMetaConstraintValue(String constraintName) {
        constraintName == 'bindable' ? value : null
    }
}

class ShapeTypedValue extends ShapeMetaValue {
    Class propertyType
}

class ShapeMetaMap {
    Map metaConstraints
    Object property
}

class ShapeDelegating {
    Object property
}

class ShapeSelfDelegating {

    Object getProperty() {
        this
    }
}

class ShapeThrowingValue {
    Map metaConstraints

    Object getMetaConstraintValue(String constraintName) {
        throw new IllegalStateException('no value')
    }
}
