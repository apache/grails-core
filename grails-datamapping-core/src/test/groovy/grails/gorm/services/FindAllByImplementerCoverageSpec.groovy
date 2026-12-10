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
package grails.gorm.services

import spock.lang.Issue
import spock.lang.Specification

import org.codehaus.groovy.control.MultipleCompilationErrorsException

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.simple.SimpleMapDatastore

/**
 * Exercises dynamic finder parameter validation through Data Service compilation.
 */
class FindAllByImplementerCoverageSpec extends Specification {

    @Issue('https://github.com/apache/grails-core/issues/17280')
    void 'operator-specific finder arguments execute through the public Data Service API'() {
        given:
        def datastore = new SimpleMapDatastore(FinderRecord)
        def service = datastore.getService(FinderRecordService)
        new FinderRecord(code: 'A', creator: null, age: 20).save(flush: true, failOnError: true)
        new FinderRecord(code: 'B', creator: 'writer', age: 30).save(flush: true, failOnError: true)
        new FinderRecord(code: 'C', creator: 'writer', age: 20).save(flush: true, failOnError: true)

        expect:
        service.findAllByCodeInList(['A', 'C'])*.code.sort() == ['A', 'C']
        service.findAllByCodeInList([]).empty
        service.findAllByCodeNotInList(['A', 'C'] as Set)*.code == ['B']
        service.findAllByAgeAndCodeInList(20, ['A', 'B'])*.code == ['A']
        service.findAllByCodeInListAndAge(['A', 'B'], 30)*.code == ['B']
        service.listByCodeInList(['A', 'B', 'C'], [sort: 'code', order: 'desc', max: 1])*.code == ['C']
        service.findByCodeInList(['B']).code == 'B'
        service.countByCodeNotInList(['A'] as Set) == 2
        service.findAllByCodeNotInList(['A', 'C'])*.code == ['B']
        service.findByCodeNotInList(['A', 'C'] as Set).code == 'B'
        service.findAllByCodeInList(['A', 'C'] as Set)*.code.sort() == ['A', 'C']
        service.findAllByCreatorIsNullAndAge(20)*.code == ['A']
        service.findAllByCreatorIsNotNullAndAge(20)*.code == ['C']
        service.findAllByCreatorIsNull([max: 1])*.code == ['A']
        service.findAllByAgeBetweenAndCode(10, 25, 'A')*.code == ['A']
        service.findAllByAgeBetweenAndCode(10, 25, 'B').empty
        service.findAllByCodeAndAgeBetween('B', 25, 35, [max: 1])*.code == ['B']
        service.findAllByAgeInRangeAndCode(15..25, 'C')*.code == ['C']
        service.findAllByAgeInRangeAndCode(15..25, 'C', [max: 1])*.code == ['C']

        cleanup:
        datastore?.close()
    }

    @Issue('https://github.com/apache/grails-core/issues/17280')
    void 'finder signature #signature compiles with operator-specific arguments'() {
        given:
        def loader = new GroovyClassLoader()

        when:
        loader.parseClass("""
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
@Entity
class FinderItem {
    String code
    Integer age
}

interface FinderItemView {
    String getCode()
}
@Service(FinderItem)
interface FinderItemService {
    $signature
}
""")

        then:
        noExceptionThrown()

        cleanup:
        loader.close()

        where:
        signature << [
            'List<FinderItem> findAllByCodeInList(Collection<String> codes)',
            'List<FinderItem> findAllByCodeInList(List<String> codes)',
            'List<FinderItem> findAllByCodeNotInList(Set<String> codes)',
            'List<FinderItem> findAllByCodeInList(ArrayList<String> codes)',
            'List<FinderItem> findAllByAgeAndCodeInList(Integer age, List<String> codes)',
            'List<FinderItem> findAllByCodeInListAndAge(List<String> codes, Integer age)',
            'List<FinderItem> listByCodeNotInList(Collection<String> codes, Map args)',
            'FinderItem findByCodeInList(List<String> codes)',
            'FinderItem getByCodeNotInList(Set<String> codes)',
            'Long countByCodeInList(List<String> codes)',
            'List<FinderItemView> findAllByCodeInList(List<String> codes)',
            'FinderItemView findByCodeNotInList(Set<String> codes)',
            'FinderItem[] findAllByCodeInList(List<String> codes)',
            'List<FinderItem> findAllByCodeIsNullAndAge(Integer age)',
            'List<FinderItem> findAllByCodeIsNotNullAndAge(Integer age)',
            'List<FinderItem> findAllByCodeIsNull(Map args)',
            'List<FinderItem> findAllByAgeBetweenAndCode(Integer low, Integer high, String code)',
            'List<FinderItem> findAllByAgeNotBetweenAndCode(Integer low, Integer high, String code)',
            'List<FinderItem> findAllByAgeNotBetweenAndCode(Integer low, Integer high, String code, Map args)',
            'List<FinderItem> findAllByCodeAndAgeBetween(String code, Integer low, Integer high, Map args)',
            'List<FinderItem> findAllByAgeInRange(Range<Integer> ages)',
            'List<FinderItem> findAllByAgeInRangeAndCode(Range<Integer> ages, String code, Map args)',
            'List<FinderItem> findAllByAgeInRangeAndCode(IntRange ages, String code)'
        ]
    }

    @Issue('https://github.com/apache/grails-core/issues/17280')
    void 'finder signature #signature rejects an incompatible argument for #property'() {
        given:
        def loader = new GroovyClassLoader()

        when:
        loader.parseClass("""
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
@Entity
class FinderItem {
    String code
    Integer age
}
@Service(FinderItem)
interface FinderItemService {
    $signature
}
""")

        then:
        def exception = thrown(MultipleCompilationErrorsException)
        exception.message.contains('Cannot implement dynamic finder')
        exception.message.contains("The property [$property]")
        exception.message.contains("not compatible with the argument type [$argumentType]")

        cleanup:
        loader.close()

        where:
        signature                                                                                     | property | argumentType
        'List<FinderItem> findAllByCodeInList(String codes)'                                             | 'code'   | 'java.lang.String'
        'List<FinderItem> findAllByCodeNotInList(String codes)'                                          | 'code'   | 'java.lang.String'
        'List<FinderItem> findAllByCodeInList(String[] codes)'                                           | 'code'   | '[Ljava.lang.String;'
        'List<FinderItem> findAllByAgeInRange(List<Integer> ages)'                                       | 'age'    | 'java.util.List'
        'List<FinderItem> findAllByAgeBetween(String low, Integer high)'                                 | 'age'    | 'java.lang.String'
        'List<FinderItem> findAllByAgeBetween(Integer low, String high)'                                 | 'age'    | 'java.lang.String'
        'List<FinderItem> findAllByCodeIsNullAndAge(String age)'                                         | 'age'    | 'java.lang.String'
        'List<FinderItem> findAllByAgeBetweenAndCode(Integer low, Integer high, Integer code)'            | 'code'   | 'java.lang.Integer'
        'List<FinderItem> findAllByCode(List<String> codes)'                                             | 'code'   | 'java.util.List'
        'List<FinderItem> findAllByCodeInListAndAge(List<String> codes, String age)'                      | 'age'    | 'java.lang.String'
    }

    @Issue('https://github.com/apache/grails-core/pull/17365#discussion_r4830780408')
    void 'finder signature #signature reports missing predicate arguments without a compiler crash'() {
        given:
        def loader = new GroovyClassLoader()

        when:
        loader.parseClass("""
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
@Entity
class FinderItem {
    Integer age
    Integer score
}
interface FinderItemView {
    Integer getAge()
}
@Service(FinderItem)
interface FinderItemService {
    $signature
}
""")

        then:
        def exception = thrown(MultipleCompilationErrorsException)
        exception.message.contains('Cannot implement dynamic finder')
        exception.message.contains('Not enough arguments for property [score]')
        !exception.message.contains('ArrayIndexOutOfBoundsException')

        cleanup:
        loader.close()

        where:
        signature << [
            'List<FinderItem> findAllByAgeNotBetweenAndScore(Integer lower, Integer upper)',
            'List<FinderItem> findAllByAgeNotBetweenOrScore(Integer lower, Integer upper)',
            'List<FinderItem> listByAgeNotBetweenAndScore(Integer lower, Integer upper)',
            'FinderItem findByAgeNotBetweenAndScore(Integer lower, Integer upper)',
            'FinderItem getByAgeNotBetweenAndScore(Integer lower, Integer upper)',
            'Long countByAgeNotBetweenAndScore(Integer lower, Integer upper)',
            'FinderItem[] findAllByAgeNotBetweenAndScore(Integer lower, Integer upper)',
            'List<FinderItemView> findAllByAgeNotBetweenAndScore(Integer lower, Integer upper)',
            'FinderItemView findByAgeNotBetweenAndScore(Integer lower, Integer upper)',
            'List<FinderItem> findAllByAgeNotBetweenAndScoreBetween(Integer lower, Integer upper, Integer scoreLower)'
        ]
    }

    @Issue('https://github.com/apache/grails-core/pull/17365#discussion_r4833090193')
    void 'single-expression range finder #signature rejects query options at compilation'() {
        given:
        def loader = new GroovyClassLoader()

        when:
        loader.parseClass("""
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
@Entity
class FinderItem {
    Integer age
}
interface FinderItemView {
    Integer getAge()
}
@Service(FinderItem)
interface FinderItemService {
    $signature
}
""")

        then:
        def exception = thrown(MultipleCompilationErrorsException)
        exception.message.contains('Cannot implement dynamic finder')
        exception.message.contains('A single InRange expression does not support a query-options Map')

        cleanup:
        loader.close()

        where:
        signature << [
            'List<FinderItem> findAllByAgeInRange(Range ages, Map args)',
            'List<FinderItem> listByAgeInRange(IntRange ages, Map args)',
            'FinderItem findByAgeInRange(Range<Integer> ages, Map args)',
            'FinderItem getByAgeInRange(Range<Integer> ages, Map args)',
            'Long countByAgeInRange(Range<Integer> ages, Map args)',
            'FinderItem[] findAllByAgeInRange(Range<Integer> ages, Map args)',
            'List<FinderItemView> findAllByAgeInRange(Range<Integer> ages, Map args)',
            'FinderItemView findByAgeInRange(Range<Integer> ages, Map args)'
        ]
    }

    void "test dynamic finder with a parameter type incompatible with the matched property fails to compile with a clear message"() {
        when: "age is declared as int but the finder parameter is a String"
        new GroovyClassLoader().parseClass('''
import grails.gorm.services.Service
import grails.gorm.annotation.Entity

@Service(Foo)
interface MyService {
    List<Foo> findAllByAge(String age)
}
@Entity
class Foo {
    String title
    int age
}
''')

        then:
        def e = thrown(MultipleCompilationErrorsException)
        e.message.contains('Cannot implement dynamic finder [findAllByAge]')
        e.message.contains('The property [age] has type [int]')
        e.message.contains('which is not compatible with the argument type [java.lang.String]')
    }

    void "test dynamic finder with a parameter type compatible with the matched property compiles successfully"() {
        when:
        Class service = new GroovyClassLoader().parseClass('''
import grails.gorm.services.Service
import grails.gorm.annotation.Entity

@Service(Foo)
interface MyService {
    List<Foo> findAllByAge(int age)
}
@Entity
class Foo {
    String title
    int age
}
''')

        then:
        service.isInterface()

        when:
        Class impl = service.classLoader.loadClass('$MyServiceImplementation')

        then:
        impl.getMethod('findAllByAge', int)
                .getAnnotation(org.grails.datastore.gorm.services.Implemented) != null
    }
}

@Entity
class FinderRecord {

    String code
    String creator
    Integer age

    static constraints = {
        creator nullable: true
    }
}

interface FinderRecordView {

    String getCode()
}

@Service(FinderRecord)
interface FinderRecordService {

    List<FinderRecord> findAllByCodeInList(Collection<String> codes)
    List<FinderRecord> findAllByCodeNotInList(Set<String> codes)
    List<FinderRecord> findAllByAgeAndCodeInList(Integer age, List<String> codes)
    List<FinderRecord> findAllByCodeInListAndAge(List<String> codes, Integer age)
    List<FinderRecord> listByCodeInList(List<String> codes, Map args)
    FinderRecord findByCodeInList(List<String> codes)
    Long countByCodeNotInList(Set<String> codes)
    List<FinderRecordView> findAllByCodeNotInList(Collection<String> codes)
    FinderRecordView findByCodeNotInList(Set<String> codes)
    FinderRecord[] findAllByCodeInList(Set<String> codes)
    List<FinderRecord> findAllByCreatorIsNullAndAge(Integer age)
    List<FinderRecord> findAllByCreatorIsNotNullAndAge(Integer age)
    List<FinderRecord> findAllByCreatorIsNull(Map args)
    List<FinderRecord> findAllByAgeBetweenAndCode(Integer low, Integer high, String code)
    List<FinderRecord> findAllByCodeAndAgeBetween(String code, Integer low, Integer high, Map args)
    List<FinderRecord> findAllByAgeInRangeAndCode(Range<Integer> ages, String code)
    List<FinderRecord> findAllByAgeInRangeAndCode(Range<Integer> ages, String code, Map args)
}
