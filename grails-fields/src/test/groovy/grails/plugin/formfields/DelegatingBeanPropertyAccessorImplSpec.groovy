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

import spock.lang.Specification

import grails.plugin.formfields.mock.Author
import grails.plugin.formfields.mock.Book
import org.grails.scaffolding.model.property.DomainProperty

class DelegatingBeanPropertyAccessorImplSpec extends Specification {

    void 'label keys for an indexed path are #expected when addPathFromRoot is #addPathFromRoot'() {
        given:
        def accessor = accessorFor(new Author(), 'books[0].title', ['book.title.label'], addPathFromRoot)

        expect:
        accessor.labelKeys == expected

        where:
        addPathFromRoot || expected
        false           || ['author.books.title.label', 'book.title.label']
        true            || ['author.books.title.label', 'books.title.label', 'book.title.label']
    }

    void 'each label key is listed once, in the order it was first found'() {
        given:
        def domainKeys = ['book.title.label', 'author.books.title.label', 'book.title.label']
        def accessor = accessorFor(new Author(), 'books[0].title', domainKeys, false)

        expect:
        accessor.labelKeys == ['author.books.title.label', 'book.title.label']

        and: 'the keys of the domain property are left as they were'
        domainKeys == ['book.title.label', 'author.books.title.label', 'book.title.label']
    }

    void 'without a root bean only the keys of the domain property are used'() {
        given:
        def accessor = accessorFor(null, 'title', ['book.title.label'], true)

        expect:
        accessor.labelKeys == ['book.title.label']
    }

    private DelegatingBeanPropertyAccessorImpl accessorFor(Object rootBean, String path, List<String> domainKeys,
                                                           boolean addPathFromRoot) {
        DomainProperty domainProperty = Stub(DomainProperty) {
            getName() >> 'title'
            getBeanType() >> Book
            getLabelKeys() >> domainKeys
        }
        new DelegatingBeanPropertyAccessorImpl(rootBean, null, String, path, domainProperty, addPathFromRoot)
    }
}
