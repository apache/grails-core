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
package org.grails.web.binding.bindable

import java.lang.reflect.Modifier

import groovy.transform.CompileStatic

import spock.lang.Specification
import spock.lang.Unroll

import grails.testing.gorm.DataTest
import grails.web.databinding.DataBindingUtils
import org.apache.grails.core.testing.support.ConstructedThrowables
import org.grails.validation.ConstraintEvalUtils
import org.grails.web.databinding.BindingIncludeLists

/**
 * Generates classes with every combination of property type and {@code bindable} constraint, as domain classes, as
 * validateable commands, as classes that are neither, and as subclasses that constrain again what their superclass
 * constrains, and checks for each that the properties binding leaves out, and the ones it lists as bindable, are the
 * ones an evaluation of the class's {@code constraints} blocks finds, which is how binding always found them.
 */
class BindableConstraintsEquivalenceSpec extends Specification implements DataTest {

    private static final long SEED = 20270101L
    private static final int CLASSES = 30
    private static final List<String> TYPES = ['String', 'Integer', 'BigDecimal', 'Date', 'Boolean', 'Long', 'List<String>', 'GenTarget', 'def']
    private static final List<Object> BINDABLE = [true, false, null]

    Class<?>[] getDomainClassesToMock() {
        generate().findAll { it.key.startsWith('GenDomain') || it.key == 'GenTarget' }.values() as Class<?>[]
    }

    void setup() {
        ConstraintEvalUtils.clearDefaultConstraints()
        DataBindingUtils.clearBindingCaches()
    }

    void cleanup() {
        DataBindingUtils.clearBindingCaches()
    }

    @Unroll
    void 'the bindable constraints of #name are those an evaluation of its constraints blocks finds'() {
        given:
        Class type = generate()[name]
        Map evaluated = BindingIncludeLists.evaluateConstrainedProperties(type)
        List unbindable = BindingIncludeLists.propertyNamesWithBindableValue(evaluated, false)
        List bindable = BindingIncludeLists.propertyNamesWithBindableValue(evaluated, true)

        expect: 'the lists Grails computes for the class'
        BindingIncludeLists.unbindablePropertyNames(type) == unbindable*.toString()
        BindingIncludeLists.bindablePropertyNames(type) == bindable

        and: 'what a bind of an instance naming every property leaves out, twice, so that what was kept is used too'
        2.times {
            Object target = type.getDeclaredConstructor().newInstance()
            Map source = source(type)
            DataBindingUtils.bindObjectToInstance(target, source, new ArrayList(source.keySet()), [], null)
            assert source.keySet().findAll { target."$it" == null } as Set == unbindable as Set
        }

        when: 'the constraints read are forgotten and an instance is bound again'
        DataBindingUtils.clearBindingCaches()
        ConstructedThrowables thrown = bindCounting(type)

        then: 'a domain class is read from its validator, where evaluating its constraints block would throw for each constraint'
        !name.startsWith('GenDomain') || missingLookups(thrown) == []

        where:
        name << generatedNames()
    }

    private static List<String> missingLookups(ConstructedThrowables thrown) {
        thrown.descriptions.findAll { String description ->
            description.contains('MissingPropertyException') || description.contains('MissingMethodException')
        }
    }

    @CompileStatic
    private static ConstructedThrowables bindCounting(Class type) {
        Object target = type.getDeclaredConstructor().newInstance()
        Map source = source(type)
        List include = new ArrayList(source.keySet())
        ConstructedThrowables.during {
            DataBindingUtils.bindObjectToInstance(target, source, include, [], null)
        }
    }

    private static List<String> generatedNames() {
        generate().keySet().toList()
    }

    private static Map<String, Class> cache

    private static synchronized Map<String, Class> generate() {
        if (cache != null) {
            return cache
        }
        Random random = new Random(SEED)
        StringBuilder source = new StringBuilder('''
package gen

import grails.persistence.Entity
import grails.validation.Validateable

@Entity
class GenTarget {
    String name
}
''')
        List<String> names = ['GenTarget']
        CLASSES.times { int index ->
            List<Map> properties = (0..<TYPES.size()).collect { int p ->
                [name: "p${p}", type: TYPES[p], bindable: BINDABLE[random.nextInt(BINDABLE.size())]]
            }
            String body = properties.collect { "    ${it.type} ${it.name}" }.join('\n')
            String constraints = properties.findAll { it.bindable != null }.collect {
                "        ${it.name} bindable: ${it.bindable}, nullable: true"
            }.join('\n')
            List<Map> overrides = properties.findAll { random.nextBoolean() }.collect {
                [name: it.name, bindable: BINDABLE[random.nextInt(2)]]
            }
            String subclassConstraints = overrides.collect { "        ${it.name} bindable: ${it.bindable}" }.join('\n')
            source << """
@Entity
class GenDomain${index} {
${body}
    static constraints = {
${constraints}
    }
}

@Entity
class GenDomainChild${index} extends GenDomain${index} {
    String own${index}
    static constraints = {
${subclassConstraints}
        own${index} bindable: ${random.nextBoolean()}, nullable: true
    }
}

class GenCommand${index} implements Validateable {
${body}
    static constraints = {
${constraints}
    }
}

class GenCommandChild${index} extends GenCommand${index} {
    String own${index}
    static constraints = {
${subclassConstraints}
        own${index} bindable: ${random.nextBoolean()}
    }
}

class GenPlain${index} {
${body}
    static constraints = {
${constraints}
    }
}
"""
            names.addAll(["GenDomain${index}", "GenDomainChild${index}", "GenCommand${index}", "GenCommandChild${index}",
                          "GenPlain${index}"]*.toString())
        }
        GroovyClassLoader classLoader = new GroovyClassLoader(BindableConstraintsEquivalenceSpec.classLoader)
        classLoader.parseClass(source.toString(), 'GeneratedBindableClasses.groovy')
        cache = names.collectEntries { [(it): classLoader.loadClass("gen.${it}")] }
        cache
    }

    private static Map source(Class type) {
        Map source = [:]
        for (Class current = type; current != Object; current = current.superclass) {
            current.declaredFields.each { field ->
                if (!field.synthetic && !Modifier.isStatic(field.modifiers) && (field.name ==~ /p\d+|own\d+/)) {
                    source[field.name] = value(field.type)
                }
            }
        }
        source
    }

    private static Object value(Class type) {
        if (type == String) {
            return 'v'
        }
        if (type == Integer) {
            return '7'
        }
        if (type == Long) {
            return '8'
        }
        if (type == BigDecimal) {
            return '1.5'
        }
        if (type == Date) {
            return new Date(0L)
        }
        if (type == Boolean) {
            return 'true'
        }
        if (type == List) {
            return ['a', 'b']
        }
        if (type == Object) {
            return 'anything'
        }
        [name: 'target']
    }
}
