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
import org.codehaus.groovy.ast.ModuleNode
import org.codehaus.groovy.ast.expr.ArgumentListExpression
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import org.codehaus.groovy.control.Phases

import spock.lang.Specification

/**
 * A comparison in a where-block that names a nested path of a local alias, {@code t.club.id} for
 * {@code def t = Team}, is rewritten by {@code DetachedCriteriaTransformer} into an {@code *Property} comparison
 * built from the alias text, as a comparison with {@code t.id} is. A chain that does not start at a variable stays
 * a plain value comparison. The source is compiled to the CANONICALIZATION phase, the phase the transform runs in,
 * and the AST is inspected for the call it generated; the alias methods need a live entity that this module has none of.
 */
class WhereQueryNestedAliasPathSpec extends Specification {

    private static ClassNode compileToClassNode(String source, String className) {
        CompilationUnit unit = new CompilationUnit(new GroovyClassLoader())
        def sourceUnit = unit.addSource('Source.groovy', source)
        unit.compile(Phases.CANONICALIZATION)
        ModuleNode moduleNode = sourceUnit.getAST()
        (ClassNode) moduleNode.classes.find { ClassNode cn -> cn.name == className }
    }

    private static List<MethodCallExpression> methodCallsIn(ASTNode node) {
        List<MethodCallExpression> calls = []
        CodeVisitorSupport visitor = new CodeVisitorSupport() {
            @Override
            void visitMethodCallExpression(MethodCallExpression call) {
                calls << call
                super.visitMethodCallExpression(call)
            }
        }
        node.visit(visitor)
        calls
    }

    private static List<MethodCallExpression> methodCallsNamed(ClassNode classNode, String methodName, String staticMethodName) {
        def method = classNode.methods.find { it.name == staticMethodName }
        methodCallsIn(method.code).findAll { it.methodAsString == methodName }
    }

    private static String constantArg(MethodCallExpression call, int index) {
        Expression arg = ((ArgumentListExpression) call.arguments).getExpression(index)
        ((ConstantExpression) arg).value as String
    }

    void "comparing a plain property against a nested alias path produces an eqProperty call"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasNestedVarBook {
    String someStringProperty
    String otherProperty

    static findNestedAliasVarMatch() {
        AliasNestedVarBook.where {
            def t = AliasNestedVarBook
            exists(AliasNestedVarBook.where {
                otherProperty == t.nested.id
            }.property('otherProperty'))
        }
    }
}
'''

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasNestedVarBook')
        List<MethodCallExpression> eqPropertyCalls = methodCallsNamed(classNode, 'eqProperty', 'findNestedAliasVarMatch')

        then: 'the nested alias chain on the right-hand side resolves to root alias t and produces eqProperty'
        eqPropertyCalls.any { constantArg(it, 0) == 'otherProperty' && constantArg(it, 1) == 't.nested.id' }
    }

    void "comparing an association property against a nested alias path produces an eqProperty call"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasNestedAssocBook {
    String someStringProperty
    AliasAssocPropAuthor someAssociation

    static findNestedAliasAssocMatch() {
        AliasNestedAssocBook.where {
            def t = AliasNestedAssocBook
            exists(AliasNestedAssocBook.where {
                someAssociation.assocProp == t.nested.id
            }.property('someStringProperty'))
        }
    }
}

@Entity
class AliasAssocPropAuthor {
    String assocProp
}
'''

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasNestedAssocBook')
        List<MethodCallExpression> eqPropertyCalls = methodCallsNamed(classNode, 'eqProperty', 'findNestedAliasAssocMatch')

        then: 'the association property comparison against the nested alias chain produces eqProperty'
        eqPropertyCalls.any { constantArg(it, 0) == 'assocProp' && constantArg(it, 1) == 't.nested.id' }
    }

    void "comparing an alias of the query's own root against a nested alias path produces an eqProperty call, in either order"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasOwnRootBook {
    String otherProperty

    static findOwnRootFirst() {
        AliasOwnRootBook.where {
            def t = AliasOwnRootBook
            exists(AliasOwnRootBook.where {
                def c = AliasOwnRootBook
                c.id == t.nested.id
            }.property('otherProperty'))
        }
    }

    static findOwnRootSecond() {
        AliasOwnRootBook.where {
            def t = AliasOwnRootBook
            exists(AliasOwnRootBook.where {
                def c = AliasOwnRootBook
                t.nested.id == c.id
            }.property('otherProperty'))
        }
    }
}
'''

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasOwnRootBook')

        then: 'both write the comparison of c.id with the nested path of t'
        methodCallsNamed(classNode, 'eqProperty', 'findOwnRootFirst').any { constantArg(it, 0) == 'c.id' && constantArg(it, 1) == 't.nested.id' }
        methodCallsNamed(classNode, 'eqProperty', 'findOwnRootSecond').any { constantArg(it, 0) == 'c.id' && constantArg(it, 1) == 't.nested.id' }
    }

    void "an alias declared in one method is not an alias in the next method of the class"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasLeakBook {
    String otherProperty

    static declaresTheAlias() {
        AliasLeakBook.where {
            def t = AliasLeakBook
            exists(AliasLeakBook.where {
                otherProperty == t.nested.id
            }.property('otherProperty'))
        }
    }

    static usesTAsAMap() {
        Map t = [nested: [whatever: 'x']]
        AliasLeakBook.where {
            otherProperty == t.nested.id
        }
    }
}
'''

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasLeakBook')

        then: 'the first method compares properties, the second compares with the value of its local variable'
        methodCallsNamed(classNode, 'eqProperty', 'declaresTheAlias').any { constantArg(it, 1) == 't.nested.id' }
        methodCallsNamed(classNode, 'eqProperty', 'usesTAsAMap').isEmpty()
        methodCallsNamed(classNode, 'eq', 'usesTAsAMap').any { constantArg(it, 0) == 'otherProperty' }
    }

    void "an alias declared in one where query is not an alias in a later where query of the same method"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasSameMethodBook {
    String otherProperty

    static twoQueries() {
        AliasSameMethodBook.where {
            def t = AliasSameMethodBook
            exists(AliasSameMethodBook.where {
                otherProperty == t.nested.id
            }.property('otherProperty'))
        }.list()
        Map t = [nested: [whatever: 'x']]
        AliasSameMethodBook.where {
            otherProperty == t.nested.id
        }.list()
    }
}
'''

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasSameMethodBook')

        then: 'the first query compares properties, the second compares with the value of its local variable'
        methodCallsNamed(classNode, 'setAlias', 'twoQueries').size() == 1
        methodCallsNamed(classNode, 'eqProperty', 'twoQueries').size() == 1
        methodCallsNamed(classNode, 'eq', 'twoQueries').any { constantArg(it, 0) == 'otherProperty' }
    }

    void "an alias declared in one subquery is not an alias in the next subquery of the same query"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasSiblingBook {
    String otherProperty

    static twoSubqueries() {
        AliasSiblingBook.where {
            exists(AliasSiblingBook.where {
                def c = AliasSiblingBook
                otherProperty == c.nested.id
            }.property('otherProperty'))
            exists(AliasSiblingBook.where {
                Map c = [nested: [whatever: 'x']]
                otherProperty == c.nested.id
            }.property('otherProperty'))
        }
    }
}
'''

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasSiblingBook')

        then: 'the first subquery compares properties, the second compares with the value of its local variable'
        methodCallsNamed(classNode, 'setAlias', 'twoSubqueries').size() == 1
        methodCallsNamed(classNode, 'eqProperty', 'twoSubqueries').size() == 1
        methodCallsNamed(classNode, 'eq', 'twoSubqueries').any { constantArg(it, 0) == 'otherProperty' }
    }

    void "an alias of a property keeps writing its comparison on the association"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasOfPropertyBook {
    String name
    AliasOfPropertyClub club

    static findByClubName() {
        AliasOfPropertyBook.where {
            def c = club
            c.name == name
        }
    }
}

@Entity
class AliasOfPropertyClub {
    String name
}
'''

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasOfPropertyBook')

        then: 'the comparison is written inside the block of the association, as before, and not swapped to an alias path'
        methodCallsNamed(classNode, 'createAlias', 'findByClubName').size() == 1
        methodCallsNamed(classNode, 'eqProperty', 'findByClubName').any { constantArg(it, 0) == 'name' && constantArg(it, 1) == 'name' }
        methodCallsNamed(classNode, 'eqProperty', 'findByClubName').every { constantArg(it, 1) != 'c.name' }
    }

    void "comparing a property of an alias with the identifier of the queried class keeps the comparison, in either order"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasPropertyIdBook {
    String otherProperty

    static aliasFirst() {
        AliasPropertyIdBook.where {
            def t = AliasPropertyIdBook
            exists(AliasPropertyIdBook.where {
                t.club == id
            }.property('otherProperty'))
        }
    }

    static idFirst() {
        AliasPropertyIdBook.where {
            def t = AliasPropertyIdBook
            exists(AliasPropertyIdBook.where {
                id == t.club
            }.property('otherProperty'))
        }
    }
}
'''

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasPropertyIdBook')

        then: 'both write the comparison of id with t.club'
        methodCallsNamed(classNode, 'eqProperty', 'aliasFirst').any { constantArg(it, 0) == 'id' && constantArg(it, 1) == 't.club' }
        methodCallsNamed(classNode, 'eqProperty', 'idFirst').any { constantArg(it, 0) == 'id' && constantArg(it, 1) == 't.club' }
    }

    void "an alias declared in a static where field is not an alias in a method of the class"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasFieldLeakBook {
    String otherProperty

    static q = AliasFieldLeakBook.where {
        def t = AliasFieldLeakBook
        exists(AliasFieldLeakBook.where {
            otherProperty == t.nested.id
        }.property('otherProperty'))
    }

    static usesTAsAMap() {
        Map t = [nested: [whatever: 'x']]
        AliasFieldLeakBook.where {
            otherProperty == t.nested.id
        }
    }
}
'''

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasFieldLeakBook')

        then: 'the field still compares the properties, the method compares with the value of its local variable'
        methodCallsIn(classNode.getField('q').initialExpression).any { it.methodAsString == 'eqProperty' && constantArg(it, 1) == 't.nested.id' }
        methodCallsNamed(classNode, 'eqProperty', 'usesTAsAMap').isEmpty()
        methodCallsNamed(classNode, 'eq', 'usesTAsAMap').any { constantArg(it, 0) == 'otherProperty' }
    }

    void "a nested alias path compared with a captured local variable is refused, and the property of the same name is compared"() {
        given:
        String captured = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasCapturedLocalBook {
    String title

    static findCaptured() {
        def title = 'x'
        AliasCapturedLocalBook.where {
            def t = AliasCapturedLocalBook
            exists(AliasCapturedLocalBook.where {
                t.nested.id == title
            }.property('title'))
        }
    }
}
'''
        String property = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasPropertyBook {
    String title

    static findProperty() {
        AliasPropertyBook.where {
            def t = AliasPropertyBook
            exists(AliasPropertyBook.where {
                t.nested.id == title
            }.property('title'))
        }
    }
}
'''

        when:
        compileToClassNode(captured, 'AliasCapturedLocalBook')

        then: 'the comparison with a local variable is refused at compile time instead of being dropped from the query'
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('Cannot write the comparison')
        e.message.contains('t.nested.id == title')

        when:
        ClassNode classNode = compileToClassNode(property, 'AliasPropertyBook')

        then: 'the property of the queried class is compared with the alias path'
        methodCallsNamed(classNode, 'eqProperty', 'findProperty').any { constantArg(it, 0) == 'title' && constantArg(it, 1) == 't.nested.id' }
    }

    void "a closure local variable named like a property of the queried class is not that property"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasLocalIdTeam {
    String name
    AliasLocalIdClub club

    static findLocal() {
        AliasLocalIdTeam.where {
            def t = AliasLocalIdTeam
            exists(AliasLocalIdClub.where {
                def id = 2L
                t.club.id == id
            }.property('name'))
        }
    }
}

@Entity
class AliasLocalIdClub {
    String name
}
'''

        when:
        compileToClassNode(source, 'AliasLocalIdTeam')

        then: 'the comparison with a local variable is refused, not replaced by a comparison with the identifier'
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('Cannot write the comparison')
    }

    void "an alias in one branch of a condition is not an alias in the other branch"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasBranchBook {
    String otherProperty

    static findBranch(boolean flag) {
        AliasBranchBook.where {
            if (flag) {
                def t = AliasBranchBook
                exists(AliasBranchBook.where {
                    otherProperty == t.nested.id
                }.property('otherProperty'))
            } else {
                Map t = [nested: [whatever: 'x']]
                exists(AliasBranchBook.where {
                    otherProperty == t.nested.id
                }.property('otherProperty'))
            }
        }
    }
}
'''

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasBranchBook')

        then: 'only the branch that declares the alias compares properties; the other compares with the value of its map'
        methodCallsNamed(classNode, 'eqProperty', 'findBranch').size() == 1
        methodCallsNamed(classNode, 'eq', 'findBranch').any { constantArg(it, 0) == 'otherProperty' }
    }

    void "comparing a property against a property chain not rooted at a variable produces an eq call"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasNonVarRootBook {
    String otherProperty

    static Map holder() { [nested: [whatever: 'x']] }

    static findNonVarRootMatch() {
        AliasNonVarRootBook.where {
            def t = AliasNonVarRootBook
            otherProperty == holder().nested.id
        }
    }
}
'''

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasNonVarRootBook')
        List<MethodCallExpression> eqPropertyCalls = methodCallsNamed(classNode, 'eqProperty', 'findNonVarRootMatch')
        List<MethodCallExpression> eqCalls = methodCallsNamed(classNode, 'eq', 'findNonVarRootMatch')

        then: 'the right-hand chain does not start at a variable and falls back to eq'
        eqPropertyCalls.isEmpty()
        eqCalls.any { constantArg(it, 0) == 'otherProperty' }
    }

    void "#row"() {
        given:
        String source = """
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasPathTableBook {
    String title

    static run(holder) {
        AliasPathTableBook.where {
            def t = AliasPathTableBook
            ${body}
        }
    }
}
"""

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasPathTableBook')
        List<String> written = methodCallsIn(classNode.methods.find { it.name == 'run' }.code)
                .findAll { it.methodAsString ==~ /(eq|ne|gt|ge|lt|le)Property/ }
                .collect { it.methodAsString + ':' + constantArg(it, 0) + ',' + constantArg(it, 1) }

        then: 'the comparisons written between properties are the ones that follow the association to its identifier inside exists'
        written == expected

        where:
        row                                         | body                                                                                 || expected
        'the identifier inside exists'              | "exists(AliasPathTableBook.where { title == t.club.id }.property('title'))"          || ['eqProperty:title,t.club.id']
        'the sides swapped inside exists'           | "exists(AliasPathTableBook.where { t.club.id == title }.property('title'))"          || ['eqProperty:title,t.club.id']
        'an operator swapped inside exists'         | "exists(AliasPathTableBook.where { t.club.id > title }.property('title'))"           || ['ltProperty:title,t.club.id']
        'another property on the left inside exists' | "exists(AliasPathTableBook.where { t.club.name == title }.property('title'))"       || []
        'another property inside exists'            | "exists(AliasPathTableBook.where { title == t.club.name }.property('title'))"        || []
        'the identifier outside exists'             | "title == t.club.id"                                                                 || []
        'the identifier inside notExists'           | "notExists(AliasPathTableBook.where { title == t.club.id }.property('title'))"       || []
        'a path of a variable that is not an alias' | "exists(AliasPathTableBook.where { title == holder.club.id }.property('title'))"     || []
        'a property of a variable that is no alias' | "exists(AliasPathTableBook.where { holder.id == title }.property('title'))"          || []
        'a one-level path of a variable that is no alias' | "exists(AliasPathTableBook.where { title == holder.title }.property('title'))"  || []
        'a one-level alias property inside exists'  | "exists(AliasPathTableBook.where { t.title == holder.title }.property('title'))"      || []
        'the identifier of another alias property'  | "def c = club; exists(AliasPathTableBook.where { title == c.club.id }.property('title'))" || []
        'the identifier inside an inList nested in exists' | "exists(AliasPathTableBook.where { inList('title', AliasPathTableBook.where { title == t.club.id }.property('title')) }.property('title'))" || []
        'the identifier inside a notIn nested in exists' | "exists(AliasPathTableBook.where { notIn('title', AliasPathTableBook.where { title == t.club.id }.property('title')) }.property('title'))" || []
        'the identifier inside a gtAll nested in exists' | "exists(AliasPathTableBook.where { gtAll('title', AliasPathTableBook.where { title == t.club.id }.property('title')) }.property('title'))" || []
        'the identifier inside a notExists nested in exists' | "exists(AliasPathTableBook.where { notExists(AliasPathTableBook.where { title == t.club.id }.property('title')) }.property('title'))" || []
        'an alias that ends in _alias but is not the generated root' | "def club_alias = AliasPathTableBook; exists(AliasPathTableBook.where { title == club_alias.club.id }.property('title'))" || ['eqProperty:title,club_alias.club.id']
        'the identifier inside exists after an inList' | "inList('title', AliasPathTableBook.where { title == 'x' }.property('title')); exists(AliasPathTableBook.where { title == t.club.id }.property('title'))" || ['eqProperty:title,t.club.id']
        'an alias spelled like a generated root'    | "def AliasPathTableBook_alias = AliasPathTableBook; exists(AliasPathTableBook.where { title == AliasPathTableBook_alias.club.id }.property('title'))" || []
    }

    void "a comparison of the identifier of an association of an alias that the query cannot write is refused: #row"() {
        given:
        String source = """
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasRefusedBook {
    String title

    static run(holder) {
        AliasRefusedBook.where {
            def t = AliasRefusedBook
            exists(AliasRefusedBook.where { ${condition} }.property('title'))
        }
    }
}
"""

        when:
        compileToClassNode(source, 'AliasRefusedBook')

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('Cannot write the comparison')

        where:
        row                                | condition
        'a captured variable'              | 't.club.id == holder'
        'a captured variable on the left'  | 'holder == t.club.id'
        'a literal'                        | 't.club.id == 1'
        'a literal on the left'            | '1 == t.club.id'
        'a path of a variable that is no alias' | 't.club.id == holder.title'
        'a closure local variable on the left' | "def title = 'x'; title == t.club.id"
        'a closure local variable on the right' | "def title = 'x'; t.club.id == title"
    }

    void "a parameter named like an alias of another method is not that alias"() {
        given:
        String source = '''
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class AliasParameterBook {
    String title

    static declares() {
        AliasParameterBook.where {
            def t = AliasParameterBook
            exists(AliasParameterBook.where { title == t.club.id }.property('title'))
        }
    }

    static takes(t) {
        AliasParameterBook.where {
            exists(AliasParameterBook.where { title == t.club.id }.property('title'))
        }
    }
}
'''

        when:
        ClassNode classNode = compileToClassNode(source, 'AliasParameterBook')

        then: 'the alias is written in the method that declares it, and the parameter of the other method is a value'
        methodCallsNamed(classNode, 'eqProperty', 'declares').any { constantArg(it, 0) == 'title' && constantArg(it, 1) == 't.club.id' }
        methodCallsNamed(classNode, 'eqProperty', 'takes').isEmpty()
        methodCallsNamed(classNode, 'eq', 'takes').any { constantArg(it, 0) == 'title' }
    }
}
