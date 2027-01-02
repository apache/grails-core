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

import java.util.concurrent.atomic.AtomicInteger

import org.codehaus.groovy.ast.ASTNode
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.CodeVisitorSupport
import org.codehaus.groovy.ast.ModuleNode
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.Phases

import spock.lang.Specification

/**
 * An alias that a {@code where} query declares, {@code def t = Book}, is known to that query and to the closures inside it,
 * and to no other: a name that another method of the class or a sibling query declares for an alias is a variable of its
 * own in a query that reads it, so {@code t.author.name} is the value of the map the method holds, and not a path through
 * an alias. The calls the transform generated are inspected after it ran, as in {@link WhereQueryAssociationPathSpec},
 * because running them needs a live datastore, which this module has none of; the runtime scenarios are in the Hibernate 5
 * and Hibernate 7 modules.
 */
class WhereAliasScopeSpec extends Specification {

    private static final AtomicInteger COUNTER = new AtomicInteger()

    // the class names are unique across the test JVM because AstPropertyResolveUtils caches resolved properties by class name
    private static ClassNode compile(String methods) {
        String name = 'AliasScope' + COUNTER.incrementAndGet()
        CompilationUnit unit = new CompilationUnit(new GroovyClassLoader())
        def sourceUnit = unit.addSource('Source.groovy', """
import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity

class ${name}Queries {
${methods.replace('BOOK', name + 'Book')}
}

@Entity
class ${name}Book {
    String title
    ${name}Book other
}
""")
        unit.compile(Phases.CANONICALIZATION)
        ModuleNode moduleNode = sourceUnit.getAST()
        (ClassNode) moduleNode.classes.find { ClassNode cn -> cn.name == name + 'Queries' }
    }

    private static List<String> callsIn(ClassNode classNode, String method) {
        List<String> names = []
        classNode.methods.find { it.name == method }.code.visit(new CodeVisitorSupport() {
            @Override
            void visitMethodCallExpression(MethodCallExpression call) {
                names << call.methodAsString
                super.visitMethodCallExpression(call)
            }
        })
        names
    }

    void "a value read from a map the method holds is a value, though another method declares an alias with that name"() {
        given:
        ClassNode queries = compile('''
    static DetachedCriteria<BOOK> first() { BOOK.where { def t = BOOK; title != 'x' } }
    static DetachedCriteria<BOOK> second() {
        Map t = [author: [name: 'A']]
        BOOK.where { title == t.author.name }
    }
''')

        expect: 'the comparison is with the value of the map, not with a property reached through an alias'
        callsIn(queries, 'second').contains('eq')
        !callsIn(queries, 'second').contains('eqProperty')
    }

    void "an alias declared in a query is not known to a sibling query of the same method"() {
        given:
        ClassNode queries = compile('''
    static List<DetachedCriteria<BOOK>> pair() {
        DetachedCriteria<BOOK> declaring = BOOK.where { def t = BOOK; title != 'x' }
        Map t = [author: [name: 'A']]
        [declaring, BOOK.where { title == t.author.name }]
    }
''')

        expect:
        callsIn(queries, 'pair').contains('eq')
        !callsIn(queries, 'pair').contains('eqProperty')
    }

    void "an alias is known to the query that declares it"() {
        given:
        ClassNode queries = compile('''
    static DetachedCriteria<BOOK> own() { BOOK.where { def t = BOOK; title == t.title } }
''')

        expect: 'the alias still makes the comparison one of two properties'
        callsIn(queries, 'own').contains('eqProperty')
    }

    void "an alias is known to a subquery inside the query that declares it"() {
        given:
        ClassNode queries = compile('''
    static DetachedCriteria<BOOK> outer() { BOOK.where { def t = BOOK; exists(BOOK.where { title == t.title }.property('title')) } }
''')

        expect: 'the comparison inside the subquery is still one of two properties'
        callsIn(queries, 'outer').contains('eqProperty')
    }

    void "an alias that a static field declares is not known to a later method"() {
        given:
        ClassNode queries = compile('''
    static final DetachedCriteria<BOOK> FIELD = BOOK.where { def t = BOOK; title != 'x' }
    static DetachedCriteria<BOOK> later() {
        Map t = [author: [name: 'A']]
        BOOK.where { title == t.author.name }
    }
''')

        expect:
        callsIn(queries, 'later').contains('eq')
        !callsIn(queries, 'later').contains('eqProperty')
    }

    void "two sibling queries that each declare the same alias name each read it as an alias"() {
        given:
        ClassNode queries = compile('''
    static List<DetachedCriteria<BOOK>> both() {
        [BOOK.where { def t = BOOK; title == t.title }, BOOK.where { def t = BOOK; title == t.title }]
    }
''')

        expect:
        callsIn(queries, 'both').count { it == 'eqProperty' } == 2
    }

    void "an alias for an association of the queried class is not known to another method"() {
        given:
        ClassNode queries = compile('''
    static DetachedCriteria<BOOK> first() { BOOK.where { def a = other; a.title == 'x' } }
    static DetachedCriteria<BOOK> second() {
        Map a = [x: [y: 'A']]
        BOOK.where { title == a.x.y }
    }
''')

        expect:
        callsIn(queries, 'second').contains('eq')
        !callsIn(queries, 'second').contains('eqProperty')
    }

    void "an alias declared in an aggregate closure is not known to the next aggregate"() {
        given:
        ClassNode queries = compile('''
    def run() {
        BOOK.where {
            id == max(id).of { def t = BOOK; title == 'a' } || id == min(id).of {
                Map t = [other: [title: 'b']]
                title == t.other.title
            }
        }
    }
''')

        expect: 'the second aggregate compares with the value of its map'
        callsIn(queries, 'run').count('eqProperty') == 0
    }

    void "a where query derived from a variable keeps the aliases that the variable's query declares"() {
        given:
        ClassNode queries = compile('''
    def run() {
        def base = BOOK.where {
            def t = BOOK
            title != 'x'
        }
        base.where { title == t.title }
    }
''')

        expect:
        callsIn(queries, 'run').count('eqProperty') == 1
    }
}
