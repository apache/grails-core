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

import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.VariableScope
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.stmt.BlockStatement
import spock.lang.Specification

class AggregateSubqueryBuilderSpec extends Specification {

    void "a closure of the application that declares no parameter gets one with the new name"() {
        when:
        ClosureExpression closure = AggregateSubqueryBuilder.projections('avg', 'qty', new VariableScope(), null, { 'chosen' })

        then:
        closure.parameters*.name == ['chosen']
        closure.code.statements.size() == 1
        closure.code.statements[0].expression.methodAsString == 'avg'
        closure.code.statements[0].expression.objectExpression.objectExpression.name == 'chosen'
    }

    void "the parameter that the application declares is kept and receives the projection"() {
        given:
        Parameter declared = new Parameter(ClassHelper.OBJECT_TYPE, 'sub')
        ClosureExpression user = new ClosureExpression([declared] as Parameter[], new BlockStatement())
        user.variableScope = new VariableScope()

        when:
        ClosureExpression projections = AggregateSubqueryBuilder.projections('max', 'qty', new VariableScope(), user, {
            throw new AssertionError((Object) 'no name is needed')
        })
        ClosureExpression combined = AggregateSubqueryBuilder.append(user, projections)

        then:
        combined.parameters*.name == ['sub']
        combined.code.statements.size() == 1
        combined.variableScope.getDeclaredVariable('sub').is(declared)
    }
}
