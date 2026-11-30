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
package grails.gorm.tests

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * An unqualified query inside a where query, such as a subquery, is a query on the class that the enclosing query names,
 * wherever the enclosing query is written, and a criteria that a constructor keeps in a field keeps the restrictions
 * that the first method adds to it.
 */
@Issue('https://github.com/apache/grails-core/issues/17177')
class WhereQueryNestedCallClassSpec extends Specification {

    @Shared
    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(NestedCallPerson, NestedCallBook)

    private static final Map<String, String> HOLDERS = [
        'a class that is not a domain class' : 'class NestedCallHolder {',
        'another domain class'               : '@Entity class NestedCallHolder { Integer pages',
    ]

    private static Class<?> compile(String body) {
        new GroovyClassLoader(WhereQueryNestedCallClassSpec.classLoader).parseClass("""
import grails.gorm.annotation.Entity
import grails.gorm.tests.NestedCallBook
import grails.gorm.tests.NestedCallPerson
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
${body}
}
""")
    }

    @Unroll
    void 'an unqualified subquery on #subquery, in a where query that #holder writes, restricts the class the query names'() {
        given:
        Class<?> type = compile("${HOLDERS[holder]}\n static query() { NestedCallPerson.where { ${subquery} } }")

        when:
        DetachedCriteria inner = type.query().criteria[0].value

        then:
        inner.persistentEntity.javaClass == NestedCallPerson
        inner.criteria*.property == [restricted]

        where:
        [holder, row] << [HOLDERS.keySet().toList(), [
            ["firstName in where { lastName == 'Simpson' }.firstName", 'lastName'],
            ["age > where { age > 18 }.avg('age')", 'age'],
        ]].combinations()
        subquery = row[0]
        restricted = row[1]
    }

    @Unroll
    void 'a subquery #place restricts the class the query names'() {
        given:
        Class<?> type = compile("""class NestedCallHolder {
    static first() { NestedCallPerson.where { age > 1 } }
    static query() { ${query} }""")
        type.first()

        when:
        DetachedCriteria inner = type.query().criteria.last().value

        then:
        inner.persistentEntity.javaClass == NestedCallPerson
        inner.criteria*.property.contains('lastName')

        where:
        place                                   | query
        'in a third chained where'              | "NestedCallPerson.where { age > 1 }.where { age < 90 }.where { inList 'firstName', where { lastName == 'x' }.property('firstName') }"
        'in a where on a criteria that is kept' | "NestedCallPerson.adults.where { firstName in where { lastName == 'x' }.firstName }"
    }

    void 'a where query beside an anonymous class that implements a trait compiles'() {
        when:
        compile('''trait NestedCallGreeter {
    String greet(String name) { "hi $name" }
}

@ApplyDetachedCriteriaTransform
class NestedCallHolder {
    static query(String name) {
        def greeter = new NestedCallGreeter() {}
        NestedCallPerson.where { firstName == name || age > 1 }
    }''')

        then:
        noExceptionThrown()
    }

    void 'a criteria that a constructor keeps in a field keeps the restriction that the first method adds'() {
        given:
        Class<?> type = compile('''class NestedCallHolder {
    def books
    NestedCallHolder() { books = NestedCallBook.where { pages > 0 } }
    def titled() { books.where { title == 'x' } }''')

        expect:
        type.getDeclaredConstructor().newInstance().titled().criteria*.property == ['pages', 'title']
    }
}

@Entity
class NestedCallPerson {
    String firstName
    String lastName
    Integer age

    static DetachedCriteria<NestedCallPerson> adults = where { age >= 18 }
}

@Entity
class NestedCallBook {
    String title
    Integer pages
}
