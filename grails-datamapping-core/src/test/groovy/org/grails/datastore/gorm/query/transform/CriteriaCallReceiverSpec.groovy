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
package org.grails.datastore.gorm.query.transform

import java.lang.reflect.Modifier

import org.codehaus.groovy.ast.expr.ArgumentListExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.expr.VariableExpression
import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.gorm.query.criteria.AbstractDetachedCriteria

class CriteriaCallReceiverSpec extends Specification {

    void "every method of a detached criteria is classified: a new one has to be added here or return a criteria"() {
        when:
        Set<String> names = AbstractDetachedCriteria.methods
                .findAll { it.declaringClass == AbstractDetachedCriteria && !Modifier.isStatic(it.modifiers) && !it.name.contains('$') }*.name as Set

        then: 'the methods that run the query or read from it stay with the caller'
        (names - CriteriaCallReceiver.CRITERIA_METHODS) as TreeSet == [
                'getAlias', 'getCriteria', 'getFetchStrategies', 'getJoinTypes', 'getMetaClass', 'getOrders', 'getPersistentClass',
                'getPersistentEntity', 'getProjectionList', 'getProjections', 'getSupersededJoinTypes', 'methodMissing',
                'propertyMissing', 'setMetaClass', 'setProjectionList'
        ] as TreeSet
    }

    @Unroll
    void "#method builds the query, so a call to it in the block goes to the block"() {
        expect:
        CriteriaCallReceiver.CRITERIA_METHODS.contains(method)

        where:
        method << ['lt', 'or', 'add', 'createAlias', 'join', 'select', 'projections', 'sort', 'offset', 'max', 'where']
    }

    @Unroll
    void "a call without a receiver to #method #outcome in a data service: #dataService"() {
        given:
        MethodCallExpression call = implicitCall(method)

        when:
        call.visit(new CriteriaCallReceiver([] as Set, dataService))

        then:
        call.implicitThis == !moved
        (call.objectExpression instanceof MethodCallExpression) == moved

        where:
        method   | dataService | moved
        'lt'     | true        | true
        'add'    | true        | true
        'lt'     | false       | false
        'order4' | true        | false
        outcome = moved ? 'goes to the delegate' : 'stays as written'
    }

    void "a call whose receiver the transformation generated goes to the delegate in any query"() {
        given:
        VariableExpression generated = new VariableExpression('this')
        MethodCallExpression call = new MethodCallExpression(generated, 'anything', new ArgumentListExpression())
        Set<Expression> receivers = Collections.newSetFromMap(new IdentityHashMap<Expression, Boolean>())
        receivers.add(generated)

        when:
        call.visit(new CriteriaCallReceiver(receivers, false))

        then:
        call.objectExpression.methodAsString == 'getDelegate'
    }

    private static MethodCallExpression implicitCall(String method) {
        MethodCallExpression call = new MethodCallExpression(new VariableExpression('this'), method, new ArgumentListExpression())
        call.implicitThis = true
        call
    }
}
