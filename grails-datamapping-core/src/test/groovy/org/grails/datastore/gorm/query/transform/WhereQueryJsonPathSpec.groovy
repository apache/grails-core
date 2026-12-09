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

import org.codehaus.groovy.ast.ASTNode
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.CodeVisitorSupport
import org.codehaus.groovy.ast.expr.ArgumentListExpression
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import org.codehaus.groovy.control.Phases

import spock.lang.Specification

/**
 * A where query that reads into a property able to hold a JSON document, as {@code attributes.color == 'red'},
 * compiles to the criterion on the dotted name, {@code eq('attributes.color', 'red')}, which the query checks
 * against the mapping when it runs. A path through an association or into an embedded property compiles as before.
 */
class WhereQueryJsonPathSpec extends Specification {

    // The class names must be unique across the test JVM: AstPropertyResolveUtils caches properties by class name
    private static final String DOMAIN = '''
import grails.gorm.annotation.Entity

@Entity
class JsonWhereBook {
    Map<String, Object> attributes
    List<String> tags
    JsonWhereDimensions dimensions
    String raw
    JsonWhereAddress address
    JsonWhereAuthor author
    JsonWhereKind kind
    Date published
    Set<JsonWhereAuthor> authors

    static hasMany = [authors: JsonWhereAuthor]
    static embedded = ['address']
}

@Entity
class JsonWhereAuthor {
    String name
    Map<String, Object> profile
}

class JsonWhereDimensions {
    Integer width
}

class JsonWhereAddress {
    String city
}

enum JsonWhereKind {
    NEW
}
'''

    private static final String QUERIES = '''
import grails.gorm.DetachedCriteria

class JsonWhereQueries {
    DetachedCriteria<JsonWhereBook> mapMember() { JsonWhereBook.where { attributes.color == 'red' } }
    DetachedCriteria<JsonWhereBook> nestedMember() { JsonWhereBook.where { attributes.size.width > 2 } }
    DetachedCriteria<JsonWhereBook> listElement() { JsonWhereBook.where { tags[0] == 'a' } }
    DetachedCriteria<JsonWhereBook> elementInPath() { JsonWhereBook.where { attributes.lines[1].code == 'b' } }
    DetachedCriteria<JsonWhereBook> plainClass() { JsonWhereBook.where { dimensions.width >= 2 } }
    DetachedCriteria<JsonWhereBook> text() { JsonWhereBook.where { raw.r == 1 } }
    DetachedCriteria<JsonWhereBook> inList() { JsonWhereBook.where { attributes.color in ['red', 'blue'] } }
    DetachedCriteria<JsonWhereBook> range() { JsonWhereBook.where { attributes.size in 1..3 } }
    DetachedCriteria<JsonWhereBook> like() { JsonWhereBook.where { attributes.color =~ 're%' } }
    DetachedCriteria<JsonWhereBook> nullMember() { JsonWhereBook.where { attributes.color == null } }
    DetachedCriteria<JsonWhereBook> functionOnMember() { JsonWhereBook.where { lower(attributes.color) == 'red' } }
    DetachedCriteria<JsonWhereBook> inAssociationBlock() { JsonWhereBook.where { author { profile.city == 'Oslo' } } }
    DetachedCriteria<JsonWhereBook> embeddedMember() { JsonWhereBook.where { address.city == 'Oslo' } }
    DetachedCriteria<JsonWhereBook> association() { JsonWhereBook.where { author.name == 'Ann' } }
    DetachedCriteria<JsonWhereBook> toManyAssociation() { JsonWhereBook.where { authors.name == 'Ann' } }
    DetachedCriteria<JsonWhereBook> dateMember() { JsonWhereBook.where { published.time == 1L } }
}
'''

    void 'a where query #description compiles to #expected'() {
        given:
        ClassNode queries = compile(DOMAIN + QUERIES, 'JsonWhereQueries')

        expect:
        criteriaCalls(queries, method) == expected

        where:
        description                                       | method               || expected
        'on a member of a map'                            | 'mapMember'          || ['eq(attributes.color)']
        'on a nested member of a map'                     | 'nestedMember'       || ['gt(attributes.size.width)']
        'on an element of a list'                         | 'listElement'        || ['eq(tags[0])']
        'on a member of an element in a path'             | 'elementInPath'      || ['eq(attributes.lines[1].code)']
        'on a property of a class the entity does not embed' | 'plainClass'      || ['ge(dimensions.width)']
        'on a member of a text'                           | 'text'               || ['eq(raw.r)']
        'with in'                                         | 'inList'             || ['inList(attributes.color)']
        'with a range'                                    | 'range'              || ['between(attributes.size)']
        'with =~, which is ilike'                         | 'like'               || ['ilike(attributes.color)']
        'comparing with null'                             | 'nullMember'         || ['isNull(attributes.color)']
        'with a function'                                 | 'functionOnMember'   || ['add(?)']
        'in an association block'                         | 'inAssociationBlock' || ['author(?)', 'eq(profile.city)']
        'on an embedded property, as before'              | 'embeddedMember'     || ['address(?)', 'eq(city)']
        'through an association, as before'               | 'association'        || ['author(?)', 'eq(name)']
        'through a to-many association, as before'       | 'toManyAssociation'  || ['authors(?)', 'eq(name)']
        'on a member of a date, as before'                | 'dateMember'         || ['eq(time)']
    }

    void 'a where query on a member of an enum is still refused when it compiles'() {
        when:
        compile(DOMAIN + '''
class JsonWhereEnumQueries {
    def enumMember() { JsonWhereBook.where { kind.name == 'NEW' } }
}
''', 'JsonWhereEnumQueries')

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('Cannot query property "name" - no such property on class JsonWhereKind exists.')
    }

    void 'a function on a member compiles to the function criterion on the dotted name'() {
        given:
        ClassNode queries = compile(DOMAIN + QUERIES, 'JsonWhereQueries')

        expect:
        methodCallsIn(queries.methods.find { it.name == 'functionOnMember' }.code)
                .collectMany { MethodCallExpression call -> constantsIn(call) }
                .contains('attributes.color')
    }

    void 'a domain class compiled before, whose embedded list cannot be read, keeps a property of a plain class as embedded'() {
        given: 'the domain classes come from a class loader, not from the source compiled'
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(DOMAIN.replace('JsonWhere', 'JsonWherePre'))

        when:
        ClassNode queries = compile(QUERIES.replace('JsonWhere', 'JsonWherePre'), 'JsonWherePreQueries', loader)

        then: 'a class the entity does not embed cannot be told from an embedded one'
        criteriaCalls(queries, 'plainClass') == ['dimensions(?)', 'ge(width)']

        and: 'a map, a list and a text still compile to the dotted name'
        criteriaCalls(queries, 'mapMember') == ['eq(attributes.color)']
        criteriaCalls(queries, 'listElement') == ['eq(tags[0])']
        criteriaCalls(queries, 'text') == ['eq(raw.r)']

        and: 'an embedded property and an association compile as before'
        criteriaCalls(queries, 'embeddedMember') == ['address(?)', 'eq(city)']
        criteriaCalls(queries, 'association') == ['author(?)', 'eq(name)']
    }

    void 'a domain class compiled before without an embedded list lets a property of a plain class compile to the dotted name'() {
        given:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass(DOMAIN.replace('JsonWhere', 'JsonWhereBare').replace("static embedded = ['address']", ''))

        when:
        ClassNode queries = compile(QUERIES.replace('JsonWhere', 'JsonWhereBare'), 'JsonWhereBareQueries', loader)

        then:
        criteriaCalls(queries, 'plainClass') == ['ge(dimensions.width)']
    }

    private static ClassNode compile(String source, String className, GroovyClassLoader loader = new GroovyClassLoader()) {
        CompilationUnit unit = new CompilationUnit(CompilerConfiguration.DEFAULT, null, loader)
        def sourceUnit = unit.addSource('Source.groovy', source)
        unit.compile(Phases.CANONICALIZATION)
        (ClassNode) sourceUnit.AST.classes.find { ClassNode cn -> cn.name == className }
    }

    /**
     * The criteria calls a query method generates, in order, as {@code name(first constant argument)}, with
     * {@code ?} for a call whose first argument is not a constant, as an association block.
     */
    private static List<String> criteriaCalls(ClassNode classNode, String methodName) {
        List<String> names = ['eq', 'ne', 'gt', 'ge', 'lt', 'le', 'like', 'rlike', 'ilike', 'inList', 'between', 'isNull', 'isNotNull',
                              'add', 'address', 'author', 'authors', 'dimensions', 'attributes']
        methodCallsIn(classNode.methods.find { it.name == methodName }.code)
                .findAll { MethodCallExpression call -> call.methodAsString in names }
                .collect { MethodCallExpression call -> "${call.methodAsString}(${firstConstant(call) ?: '?'})".toString() }
    }

    private static String firstConstant(MethodCallExpression call) {
        if (!(call.arguments instanceof ArgumentListExpression) || ((ArgumentListExpression) call.arguments).expressions.isEmpty()) {
            return null
        }
        Expression first = ((ArgumentListExpression) call.arguments).getExpression(0)
        first instanceof ConstantExpression ? ((ConstantExpression) first).value as String : null
    }

    private static List<String> constantsIn(ASTNode node) {
        List<String> constants = []
        node.visit(new CodeVisitorSupport() {
            @Override
            void visitConstantExpression(ConstantExpression expression) {
                constants << (expression.value as String)
            }
        })
        constants
    }

    private static List<MethodCallExpression> methodCallsIn(ASTNode node) {
        List<MethodCallExpression> calls = []
        node.visit(new CodeVisitorSupport() {
            @Override
            void visitMethodCallExpression(MethodCallExpression call) {
                calls << call
                super.visitMethodCallExpression(call)
            }
        })
        calls
    }
}
