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
package grails.plugin.formfields

import groovy.transform.CompileStatic

import spock.lang.Specification

import grails.core.GrailsApplication
import grails.plugin.formfields.mock.Address
import grails.plugin.formfields.mock.Author
import grails.plugin.formfields.mock.Book
import grails.plugin.formfields.mock.Person
import org.grails.config.PropertySourcesConfig

class BeanPropertyAccessorImplSpec extends Specification {

    void 'a map of properties constructs the accessor in statically compiled code, as the factory does'() {
        given:
        def bean = new Object()
        def grailsApplication = Mock(GrailsApplication)
        Map<String, Object> params = [
                rootBean: bean, rootBeanType: Object, pathFromRoot: 'name',
                beanType: Object, propertyName: 'name', propertyType: String,
                value: 'value', grailsApplication: grailsApplication,
        ]

        when:
        def accessor = construct(params)

        then:
        accessor.rootBean.is(bean)
        accessor.rootBeanType == Object
        accessor.pathFromRoot == 'name'
        accessor.beanType == Object
        accessor.propertyName == 'name'
        accessor.propertyType == String
        accessor.value == 'value'
        accessor.grailsApplication.is(grailsApplication)
        accessor.domainProperty == null
        accessor.constraints == null
    }

    void 'the map constructor takes any Map, so its signature does not depend on the Groovy version'() {
        expect:
        BeanPropertyAccessorImpl.getConstructor(Map)

        when:
        BeanPropertyAccessorImpl.getConstructor(LinkedHashMap)

        then:
        thrown(NoSuchMethodException)
    }

    void 'the positional constructor takes the bean type, property name and property type'() {
        when:
        def accessor = new BeanPropertyAccessorImpl(Object, 'name', String)

        then:
        accessor.beanType == Object
        accessor.propertyName == 'name'
        accessor.propertyType == String
        accessor.rootBean == null
    }

    void 'label keys for #path are #expected when addPathFromRoot is #addPathFromRoot'() {
        given:
        def accessor = new BeanPropertyAccessorImpl(
                rootBeanType: rootBeanType, beanType: beanType, pathFromRoot: path, propertyName: propertyName,
                grailsApplication: applicationWith(addPathFromRoot))

        expect:
        accessor.labelKeys == expected

        where:
        rootBeanType | beanType | path             | propertyName | addPathFromRoot || expected
        Person       | Person   | 'name'           | 'name'       | false           || ['person.name.label']
        Person       | Person   | 'name'           | 'name'       | true            || ['person.name.label', 'name.label']
        Person       | Address  | 'address.city'   | 'city'       | false           || ['person.address.city.label', 'address.city.label']
        Author       | Book     | 'books[0].title' | 'title'      | false           || ['author.books.title.label', 'book.title.label']
        Author       | Book     | 'books[0].title' | 'title'      | true            || ['author.books.title.label', 'books.title.label', 'book.title.label']
        Address      | Address  | 'address.city'   | 'city'       | true            || ['address.address.city.label', 'address.city.label']
    }

    private GrailsApplication applicationWith(boolean addPathFromRoot) {
        def config = new PropertySourcesConfig(['grails.plugin.fields.i18n.addPathFromRoot': addPathFromRoot])
        Stub(GrailsApplication) {
            getConfig() >> config
        }
    }

    @CompileStatic
    private static BeanPropertyAccessorImpl construct(Map<String, Object> params) {
        new BeanPropertyAccessorImpl(params)
    }
}
