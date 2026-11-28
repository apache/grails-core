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
 * A static field or static property of a domain class that holds a chain of where queries holds every query of the
 * chain, on the class that the first one names, as the same chain does in a method.
 */
@Issue('https://github.com/apache/grails-core/issues/17212')
class WhereQueryStaticFieldChainSpec extends Specification {

    @Shared
    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(ChainAuthor, ChainBook)

    private static final List<String> CHAINS = [
        'ROOT.where { id > 0 }.where { id < 9 }',
        'ROOT.whereLazy { id > 0 }.where { id < 9 }',
        'ROOT.where { id > 0 }.whereLazy { id < 9 }',
        'ROOT.where { id > 0 }.where { id < 9 }.where { id != 5 }',
    ]

    private static final Map<String, String> DECLARATIONS = [
        'a static field'                          : 'public static Object held',
        'a static property'                       : 'static held',
        'a static field declared as the criteria' : 'public static DetachedCriteria held',
    ]

    private static final Map<String, String> COMPILATIONS = [
        'dynamic'                   : '',
        'statically compiled'       : '@CompileStatic',
        'Grails statically compiled': '@GrailsCompileStatic',
    ]

    private static Class<?> holder(String compilation, String declaration, String query, String methods = '') {
        new GroovyClassLoader(WhereQueryStaticFieldChainSpec.classLoader).parseClass("""
import grails.compiler.GrailsCompileStatic
import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.tests.ChainAuthor
import grails.gorm.tests.ChainBook
import groovy.transform.CompileStatic
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

${COMPILATIONS[compilation]}
@ApplyDetachedCriteriaTransform
@Entity
class ChainHolder {
    Integer pages
    ${DECLARATIONS[declaration]} = ${query}
    ${methods}
}
""")
    }

    private static List<List> restrictions(DetachedCriteria criteria) {
        criteria.criteria.collect { [it.getClass().simpleName, it.property, it.value] }
    }

    @Unroll
    void '#declaration of a #compilation class holds the queries that a method builds, on #root with #chain'() {
        given:
        String query = chain.replace('ROOT', root)

        when:
        Class<?> type = holder(compilation, declaration, query)

        then:
        type.held.criteria.size() == chain.count('{')
        type.held.persistentEntity.javaClass.simpleName == root

        where:
        [compilation, declaration, root, chain] << [COMPILATIONS.keySet().toList(), DECLARATIONS.keySet().toList(),
                                                    ['ChainAuthor', 'ChainBook'], CHAINS].combinations()
    }

    @Unroll
    void 'the restrictions of #chain held by a static field are those of the same chain in a method'() {
        given:
        String query = chain.replace('ROOT', 'ChainAuthor')
        Class<?> type = holder('dynamic', 'a static field', query, "static built() { ${query.replaceFirst(/\.where \{ id != 5 \}$/, '')} }")

        expect: 'a method builds chains of two queries'
        restrictions(type.held).take(2) == restrictions(type.built())

        where:
        chain << CHAINS
    }

    @Unroll
    void 'an unqualified chain held by #declaration of a #compilation class keeps every query, with #chain'() {
        when:
        Class<?> type = holder(compilation, declaration, chain)

        then:
        type.held.criteria.size() == chain.count('{')
        type.held.@targetClass == type

        where:
        [compilation, declaration, chain] << [COMPILATIONS.keySet().toList(), DECLARATIONS.keySet().toList(),
                                              ['where { pages > 0 }.where { pages < 9 }',
                                               'where { pages > 0 }.where { pages < 9 }.where { pages != 5 }']].combinations()
    }

    @Unroll
    void 'statically compiled code reads the rows of a chain held by #declaration of a #compilation class'() {
        given:
        ChainAuthor.withNewSession {
            datastore.clearData()
            ['a', 'b'].each { new ChainAuthor(name: it).save(flush: true, failOnError: true) }
        }
        Class<?> type = holder(compilation, declaration, "ChainAuthor.where { name == 'a' }.where { id > 0 }",
                'static int count() { ((DetachedCriteria) held).list().size() }')

        expect:
        ChainAuthor.withNewSession { type.count() } == 1

        where:
        [compilation, declaration] << [COMPILATIONS.keySet().toList(), DECLARATIONS.keySet().toList()].combinations()
    }
}

@Entity
class ChainAuthor {
    String name
}

@Entity
class ChainBook {
    String title
}
