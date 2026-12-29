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
package org.grails.datastore.gorm.finders

import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.Restrictions

import spock.lang.Specification

/**
 * Created by graemerocher on 06/02/2017.
 */
class DynamicFinderSpec extends Specification {

    void "test build match spec"() {
        given:
        MatchSpec spec = DynamicFinder.buildMatchSpec(prefix, methodName, parameters)

        expect:
        spec.methodName == methodName
        spec.methodCallExpressions.size() == expressions
        spec.requiredArguments == parameters
        spec.prefix == prefix
        spec.queryExpression == queryExpression

        where:
        prefix   | methodName              | parameters | expressions | queryExpression    |   propertyNames
        "findBy" | "findByTitle"           | 1          |    1        | "Title"            |  ['title']
        "findBy" | "findByTitleBetween"    | 2          |    1        | "TitleBetween"     |  ['title']
        "findBy" | "findByTitleAndAuthor"  | 2          |    2        | "TitleAndAuthor"   |  ['title', 'author']
    }

    void "a finder that ends with a joining operator has no match spec"() {
        expect:
        DynamicFinder.buildMatchSpec(prefix, methodName, parameters) == null

        where:
        prefix   | methodName                      | parameters
        "findBy" | "findByTitleAndAuthorAnd"       | 2
        "findBy" | "findByTitleOrAuthorOr"         | 2
        "findBy" | "findByTitleAndAuthorInListAnd" | 2
    }

    void "a single in-range expression keeps query options separate"() {
        given:
        def mappingContext = new KeyValueMappingContext('test')
        mappingContext.addPersistentEntity(Person)
        def finder = new FindAllByFinder(mappingContext)
        def range = 18..30
        def queryOptions = [sort: 'name']

        when:
        DynamicFinderInvocation invocation = finder.createFinderInvocation(
                Person, 'findAllByAgeInRange', null, [range, queryOptions] as Object[])

        then:
        invocation.expressions*.arguments == [[range]]
        invocation.arguments == [queryOptions] as Object[]
    }

    void "a custom expression can override the required argument count"() {
        given:
        def mappingContext = new KeyValueMappingContext('test')
        mappingContext.addPersistentEntity(Person)
        def finder = new FindAllByFinder(mappingContext) {
            @Override
            protected MethodExpression findMethodExpression(Class clazz, String expression) {
                expression == 'AgeOutside' ? new Outside(clazz, 'age') : super.findMethodExpression(clazz, expression)
            }
        }
        def queryOptions = [sort: 'name']

        when:
        DynamicFinderInvocation invocation = finder.createFinderInvocation(
                Person, 'findAllByAgeOutside', null, [18, 30, queryOptions] as Object[])

        then:
        invocation.expressions*.arguments == [[18, 30]]
        invocation.arguments == [queryOptions] as Object[]
    }

    private static class Person {
        Long id
        Integer age
        String name
    }

    private static class Outside extends MethodExpression {

        Outside(Class<?> targetClass, String propertyName) {
            super(targetClass, propertyName)
        }

        @Override
        int getArgumentsRequired() {
            2
        }

        @Override
        Query.Criterion createCriterion() {
            Restrictions.disjunction(
                    Restrictions.lt(propertyName, arguments[0]),
                    Restrictions.gt(propertyName, arguments[1]))
        }
    }
}
