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

import org.codehaus.groovy.ast.VariableScope
import org.codehaus.groovy.ast.builder.AstBuilder
import org.codehaus.groovy.ast.stmt.BlockStatement
import org.codehaus.groovy.control.CompilePhase
import spock.lang.Specification
import spock.lang.Unroll

class SubqueryParameterNamesSpec extends Specification {

    @Unroll
    void "the name of a variable that the block #how is reported"() {
        expect:
        SubqueryParameterNames.variableNamesIn(statements(code)).contains('$subquery')

        where:
        how                    | code
        'declares'             | 'def $subquery = 1'
        'declares in a tuple'  | 'def ($subquery, other) = [1, 2]'
        'reads'                | 'qty < $subquery'
        'loops over'           | 'for ($subquery in [1]) { }'
        'declares in a nested' | '[1].each { def $subquery = it }'
    }

    void "the parameters of the closures inside a statement are reported"() {
        expect:
        SubqueryParameterNames.parameterNamesIn(statements('a { x -> b { y -> } }')).containsAll(['x', 'y'])
        SubqueryParameterNames.parameterNamesIn(null).empty
        SubqueryParameterNames.variableNamesIn(null).empty
    }

    void "a name that is taken gets a longer one"() {
        given:
        VariableScope parent = new VariableScope()
        parent.putDeclaredVariable(new org.codehaus.groovy.ast.Parameter(org.codehaus.groovy.ast.ClassHelper.OBJECT_TYPE, '$subquery$$'))
        VariableScope scope = new VariableScope(parent)

        expect:
        SubqueryParameterNames.choose(new VariableScope(), [] as Set, [] as Set) == '$subquery'
        SubqueryParameterNames.choose(scope, ['$subquery'] as Set, ['$subquery$'] as Set) == '$subquery$$$'
    }

    private static BlockStatement statements(String code) {
        new AstBuilder().buildFromString(CompilePhase.CONVERSION, false, code)[0] as BlockStatement
    }
}
