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
import spock.lang.TempDir

import jakarta.persistence.criteria.JoinType
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.simple.SimpleMapDatastore

/**
 * Exercises dynamic finder parameter validation through Data Service compilation.
 */
class FindAllByImplementerCoverageSpec extends Specification {

    @TempDir
    File temporaryDirectory

    void 'multiple annotation join types are rejected for #signature'() {
        given:
        def loader = new GroovyClassLoader()

        when:
        loader.parseClass("""
import grails.gorm.annotation.Entity
import grails.gorm.services.Join
import grails.gorm.services.Service
import jakarta.persistence.criteria.JoinType
@Entity
class JoinTypeRecord {
    String code
    JoinTypeAuthor author
}
@Entity
class JoinTypeAuthor {
    String name
}
@Service(JoinTypeRecord)
interface JoinTypeService {
    @Join(value = 'author', type = [JoinType.INNER, JoinType.LEFT])
    $signature
}
""")

        then:
        def exception = thrown(MultipleCompilationErrorsException)
        exception.message.contains('Only one join type is allowed')

        cleanup:
        loader.close()

        where:
        signature << [
            'List<JoinTypeRecord> findAllByCode(String code)',
            'JoinTypeRecord findById(Long id)',
            'JoinTypeRecord findByCode(String code)',
            'Long countByCode(String code)'
        ]
    }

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
        service.findAllByAgeBetween(10, 25)*.code.sort() == ['A', 'C']
        service.findAllByCodeAndAgeBetween('B', 25, 35, [max: 1])*.code == ['B']
        service.findAllByAgeInRangeAndCode(15..25, 'C')*.code == ['C']
        service.findAllByAgeInRangeAndCode(15..25, 'C', [max: 1])*.code == ['C']
        service.findAllByCreatorIsNullAndAgeNotInRange(25..35)*.code == ['A']
        service.findAllByAgeNotInRangeAndCode(25..35, 'C', [max: 1])*.code == ['C']
        service.findByAgeNotInRangeAndCode(25..35, 'C').code == 'C'
        service.countByCreatorIsNullAndAgeNotInRange(25..35) == 1
        service.findById(FinderRecord.findByCode('A').id).code == 'A'
        service.findByIdAndCreatorNotIsNull(FinderRecord.findByCode('A').id) == null
        service.findByIdAndCreatorNotIsNull(FinderRecord.findByCode('B').id).code == 'B'
        service.getByIdAndCreatorNotIsNull(FinderRecord.findByCode('A').id) == null
        service.findOneByIdAndCreatorNotIsNull(FinderRecord.findByCode('A').id) == null

        cleanup:
        datastore?.close()
    }

    @Issue('https://github.com/apache/grails-core/pull/17365#discussion_r4941185458')
    void 'incomplete finder falls back to an equality query when the parameter names a domain property'() {
        given:
        def datastore = new SimpleMapDatastore(FinderRecord)
        def service = datastore.getService(FinderRecordService)
        new FinderRecord(code: 'A', age: 20).save(flush: true, failOnError: true)
        new FinderRecord(code: 'B', age: 30).save(flush: true, failOnError: true)

        expect:
        service.findAllByAgeBetween(20)*.code == ['A']
        service.findAllByAgeBetween(30)*.code == ['B']
        service.findAllByAgeBetween(25).empty

        cleanup:
        datastore?.close()
    }

    @Issue('https://github.com/apache/grails-core/pull/17365#discussion_r4981306815')
    void 'dynamically typed options on #method apply pagination and sorting'() {
        given:
        def datastore = new SimpleMapDatastore(FinderRecord)
        def service = datastore.getService(serviceType)
        new FinderRecord(code: 'A').save(flush: true, failOnError: true)
        new FinderRecord(code: 'M', creator: 'writer').save(flush: true, failOnError: true)
        new FinderRecord(code: 'Z').save(flush: true, failOnError: true)
        Map ascending = Collections.unmodifiableMap([max: 1, sort: 'code'])
        Map descending = Collections.unmodifiableMap([max: 1, sort: 'code', order: 'desc'])

        expect:
        service."$method"('%', ascending)*.code == ['A']
        service."$method"('%', descending)*.code == ['Z']
        ascending == [max: 1, sort: 'code']
        descending == [max: 1, sort: 'code', order: 'desc']

        cleanup:
        datastore?.close()

        where:
        method                              | serviceType
        'findAllByCodeLike'                  | DynamicOptionsFinderService
        'findAllByCodeLike'                  | ObjectOptionsFinderService
        'listByCodeLike'                     | DynamicOptionsFinderService
        'findAllByCodeLikeAndCreatorIsNull'  | DynamicOptionsFinderService
    }

    @Issue('https://github.com/apache/grails-core/pull/17365#discussion_r4981306800')
    void 'identity Between bounds precede the optional query options map'() {
        given:
        def datastore = new SimpleMapDatastore(FinderRecord)
        def service = datastore.getService(FinderRecordService)
        def first = new FinderRecord(code: 'A').save(flush: true, failOnError: true)
        def second = new FinderRecord(code: 'B').save(flush: true, failOnError: true)
        def third = new FinderRecord(code: 'C').save(flush: true, failOnError: true)
        Map options = Collections.unmodifiableMap([max: 1, sort: 'code', order: 'desc'])

        expect:
        service.findAllByIdBetweenAndCreatorIsNull(first.id, third.id, options)*.code == ['C']
        service.findAllByIdNotBetweenAndCreatorIsNull(second.id, second.id, options)*.code == ['C']
        service.findAllByIdNotBetweenAndCreatorIsNull(first.id, third.id, options).empty
        options == [max: 1, sort: 'code', order: 'desc']

        cleanup:
        datastore?.close()
    }

    @Issue('https://github.com/apache/grails-core/pull/17365#discussion_r4941185448')
    void 'joined finder #methodName preserves caller options #options'() {
        given:
        def datastore = new SimpleMapDatastore(JoinedFinderRecord, JoinedFinderAuthor)
        def service = datastore.getService(JoinedFinderService)
        def author = new JoinedFinderAuthor(name: 'writer').save(flush: true, failOnError: true)
        new JoinedFinderRecord(code: 'A', author: author).save(flush: true, failOnError: true)
        new JoinedFinderRecord(code: 'B', author: author).save(flush: true, failOnError: true)
        def originalOptions = options == null ? null : new LinkedHashMap(options)

        when:
        def codes = methodName == 'findAllByCodeNotInList' ? ['Z'] : ['A', 'B']
        def results = service."$methodName"(codes, options)

        then:
        results*.code == expectedCodes
        results*.author*.name == expectedCodes.collect { 'writer' }
        options == originalOptions

        cleanup:
        datastore?.close()

        where:
        methodName            | options                                                         | expectedCodes
        'findAllByCodeInList'  | Collections.singletonMap('max', 1)                              | ['A']
        'findAllByCodeInList'  | [max: 1, sort: 'code', order: 'desc']                             | ['B']
        'findAllByCodeInList'  | Collections.unmodifiableMap([max: 1, sort: 'code', order: 'desc']) | ['B']
        'findAllByCodeInList'  | [max: 1, fetch: [author: 'select']]                               | ['A']
        'findAllByCodeInList'  | Collections.unmodifiableMap([max: 1, fetch: Collections.singletonMap('author', JoinType.INNER)]) | ['A']
        'listByCodeInList'     | Collections.unmodifiableMap([max: 1, fetch: Collections.singletonMap('author', JoinType.LEFT)]) | ['A']
        'findAllByCodeInList'  | [max: 1, fetch: 'join']                                           | ['A']
        'findAllByCodeInList'  | [max: 1, fetch: ['author']]                                       | ['A']
        'findAllByCodeInList'  | [max: 1, fetch: true]                                             | ['A']
        'findAllByCodeInList'  | [max: 1, fetch: null]                                             | ['A']
        'findAllByCodeInList'  | null                                                            | ['A', 'B']
        'listByCodeInList'     | Collections.unmodifiableMap([max: 1, sort: 'code', order: 'desc']) | ['B']
        'findAllByCodeNotInList' | Collections.unmodifiableMap([max: 1, sort: 'code', order: 'desc']) | ['B']
    }

    @Issue('https://github.com/apache/grails-core/pull/17365#pullrequestreview-6381799226')
    void 'joined map predicate is not mistaken for query options'() {
        given:
        def datastore = new SimpleMapDatastore(JoinedFinderRecord, JoinedFinderAuthor)
        def service = datastore.getService(JoinedFinderService)
        def author = new JoinedFinderAuthor(name: 'writer').save(flush: true, failOnError: true)
        new JoinedFinderRecord(code: 'A', author: author, attributes: [colour: 'blue']).save(flush: true, failOnError: true)
        new JoinedFinderRecord(code: 'B', author: author, attributes: [colour: 'red']).save(flush: true, failOnError: true)
        Map attributes = Collections.singletonMap('colour', 'blue')

        expect:
        service.findAllByAttributes(attributes)*.code == ['A']
        service.findByAttributes(attributes).code == 'A'
        service.findAllByAttributes(attributes, null)*.code == ['A']
        attributes == [colour: 'blue']

        cleanup:
        datastore?.close()
    }

    @Issue('https://github.com/apache/grails-core/pull/17365#discussion_r4941185424')
    void 'negated finder #methodName preserves Data Service query options'() {
        given:
        def datastore = new SimpleMapDatastore(FinderRecord)
        def service = datastore.getService(FinderRecordService)
        new FinderRecord(code: 'A', age: 10).save(flush: true, failOnError: true)
        new FinderRecord(code: 'A', age: 20).save(flush: true, failOnError: true)
        new FinderRecord(code: 'A', age: 30).save(flush: true, failOnError: true)
        new FinderRecord(code: 'B', age: 40).save(flush: true, failOnError: true)

        expect:
        service."$methodName"(*(arguments + [[sort: 'age', order: 'desc']]))*.age == expectedAges
        service."$methodName"(*(arguments + [[sort: 'age', order: 'desc', max: 1, offset: 1]]))*.age == [expectedAges[1]]

        cleanup:
        datastore?.close()

        where:
        methodName                       | arguments      | expectedAges
        'findAllByAgeNotBetweenAndCode'   | [20, 25, 'A']  | [30, 10]
        'findAllByCodeAndAgeNotBetween'   | ['A', 20, 25]  | [30, 10]
        'findAllByAgeNotBetweenOrCode'    | [20, 25, 'Z']  | [40, 30, 10]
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
    FinderAuthor author
}
@Entity
class FinderAuthor {
    String name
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
            'List<FinderItem> findAllByCodeIsNull()',
            'List<FinderItem> findAllByCodeIsNull(HashMap args)',
            'List<FinderItem> findAllByCodeIsNotNull(Map options)',
            'List<FinderItem> findAllByCodeNotIsNull(Map args)',
            'FinderItem findByCodeIsNull(Map args)',
            'Long countByCodeIsNull(Map args)',
            'FinderItem[] findAllByCodeIsNull(Map args)',
            'List<FinderItemView> findAllByCodeIsNull(Map args)',
            'FinderItemView findByCodeIsNull(Map args)',
            'List<FinderItem> findAllByAgeBetweenAndCode(Integer low, Integer high, String code)',
            'List<FinderItem> findAllByAgeBetween(Integer lower, int upper)',
            'List<FinderItem> findAllByAgeBetween(int lower, Integer upper)',
            'List<FinderItem> findAllByAgeBetween(int lower, int upper)',
            'List<FinderItem> findAllByAge(int age)',
            'FinderItem findByAgeBetween(Integer lower, int upper)',
            'FinderItem getByAgeBetween(Integer lower, int upper)',
            'Long countByAgeBetween(Integer lower, int upper)',
            'FinderItem[] findAllByAgeBetween(Integer lower, int upper)',
            'List<FinderItemView> findAllByAgeBetween(Integer lower, int upper)',
            'FinderItemView findByAgeBetween(Integer lower, int upper)',
            'List<FinderItem> findAllByAgeNotBetweenAndCode(Integer low, Integer high, String code)',
            'List<FinderItem> findAllByAgeNotBetweenAndCode(Integer low, Integer high, String code, Map args)',
            'List<FinderItem> findAllByCodeAndAgeBetween(String code, Integer low, Integer high, Map args)',
            'List<FinderItem> findAllByAgeInRange(Range<Integer> ages)',
            'List<FinderItem> findAllByAgeNotInRange(Range<Integer> ages)',
            'List<FinderItem> findAllByCodeIsNullAndAgeNotInRange(Range<Integer> ages)',
            'List<FinderItem> findAllByAgeNotInRangeAndCode(IntRange ages, String code, Map args)',
            'FinderItem findByCodeIsNullAndAgeNotInRange(Range<Integer> ages)',
            'FinderItem getByCodeIsNullAndAgeNotInRange(Range<Integer> ages)',
            'Long countByCodeIsNullAndAgeNotInRange(Range<Integer> ages)',
            'FinderItem[] findAllByCodeIsNullAndAgeNotInRange(Range<Integer> ages)',
            'List<FinderItemView> findAllByCodeIsNullAndAgeNotInRange(Range<Integer> ages)',
            'FinderItemView findByCodeIsNullAndAgeNotInRange(Range<Integer> ages)',
            '@grails.gorm.services.Join("author") List<FinderItem> findAllByAgeBetween(Integer lower, Integer upper)',
            '@grails.gorm.services.Join("author") List<FinderItem> findAllByAgeBetween(Integer lower, Integer upper, Map args)',
            '@grails.gorm.services.Join("author") List<FinderItem> findAllByCodeInList(List<String> codes, HashMap options)',
            '@grails.gorm.services.Join("author") List<FinderItem> findAllByAgeInRangeAndCode(Range<Integer> ages, String code)',
            '@grails.gorm.services.Join("author") List<FinderItem> findAllByAgeInRangeAndCode(Range<Integer> ages, String code, Map args)',
            'List<FinderItem> findAllByAgeInRangeAndCode(Range<Integer> ages, String code, Map args)',
            'List<FinderItem> findAllByAgeInRangeAndCode(IntRange ages, String code)'
        ]
    }

    @Issue('https://github.com/apache/grails-core/pull/17365#discussion_r4941185441')
    void 'finder arguments accept boxing equivalence for #propertyType and #parameterType'() {
        given:
        def loader = new GroovyClassLoader()

        when:
        loader.parseClass("""
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
@Entity
class BoxingFinderItem {
    $propertyType value
}
@Service(BoxingFinderItem)
interface BoxingFinderService {
    List<BoxingFinderItem> findAllByValue($parameterType value)
    List<BoxingFinderItem> findAllByValueBetween($propertyType lower, $parameterType upper)
    List<BoxingFinderItem> findAllByValueBetween($parameterType lower, $propertyType upper)
}
""")

        then:
        noExceptionThrown()

        cleanup:
        loader.close()

        where:
        propertyType | parameterType
        'Integer'    | 'int'
        'int'        | 'Integer'
        'Long'       | 'long'
        'long'       | 'Long'
        'Short'      | 'short'
        'short'      | 'Short'
        'Byte'       | 'byte'
        'byte'       | 'Byte'
        'Double'     | 'double'
        'double'     | 'Double'
        'Float'      | 'float'
        'float'      | 'Float'
        'Boolean'    | 'boolean'
        'boolean'    | 'Boolean'
        'Character'  | 'char'
        'char'       | 'Character'
    }

    @Issue('https://github.com/apache/grails-core/pull/17365#discussion_r4941185435')
    void 'finder signature #signature rejects unconsumed non-options parameters'() {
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
        def exception = thrown(MultipleCompilationErrorsException)
        exception.message.contains('Cannot implement dynamic finder')
        exception.message.contains('Only one optional query-options Map is allowed after the predicate arguments')

        cleanup:
        loader.close()

        where:
        signature << [
            'List<FinderItem> findAllByCodeIsNull(Integer age)',
            'List<FinderItem> findAllByCodeIsNotNull(Integer age)',
            'List<FinderItem> findAllByCodeNotIsNull(Integer age)',
            'List<FinderItem> listByCodeIsNull(Integer age)',
            'FinderItem findByCodeIsNull(Integer age)',
            'FinderItem getByCodeIsNull(Integer age)',
            'Long countByCodeIsNull(Integer age)',
            'FinderItem[] findAllByCodeIsNull(Integer age)',
            'List<FinderItemView> findAllByCodeIsNull(Integer age)',
            'FinderItemView findByCodeIsNull(Integer age)',
            'List<FinderItem> findAllByCodeIsNull(Object args)',
            'List<FinderItem> findAllByCodeIsNull(Map first, Map second)',
            'List<FinderItem> findAllByCodeIsNull(Integer age, Map args)',
            'List<FinderItem> findAllByCodeIsNull(Map args, Integer age)',
            'List<FinderItem> findAllByAge(Integer age, String extra)',
            'List<FinderItem> findAllByCodeLike(String code, Integer extra)',
            'List<FinderItem> findAllByCodeLike(String code, Map first, Map second)',
            'List<FinderItem> findAllByCodeLike(String code, def first, Map second)',
            'List<FinderItem> findAllByCodeLike(String code, def first, def second)',
            'List<FinderItem> findAllByCodeInList(List<String> codes, Integer age)',
            'List<FinderItem> findAllByCodeIsNullAndAge(Integer age, String extra)',
            'List<FinderItem> findAllByAgeBetween(Integer lower, Integer upper, Map first, Map second)',
            'List<FinderItem> findAllByAgeNotBetweenAndCode(Integer lower, Integer upper, String code, String extra)',
            'List<FinderItem> findAllByAgeInRangeAndCode(Range<Integer> ages, String code, Map first, Map second)'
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
        'List<FinderItem> findAllByIdNotBetweenAndCodeIsNull(Long lower, Map args)'                      | 'id'     | 'java.util.Map'
        'List<FinderItem> findAllByIdBetweenAndCodeIsNull(Long lower, Map args)'                         | 'id'     | 'java.util.Map'
        'List<FinderItem> findAllByIdNotBetweenAndCodeIsNull(Map lower, Long upper)'                     | 'id'     | 'java.util.Map'
        'List<FinderItem> findAllByIdBetweenAndCodeIsNull(Map lower, Long upper)'                        | 'id'     | 'java.util.Map'
        'List<FinderItem> findAllByIdNotBetweenAndCodeIsNull(Long lower, String upper, Map args)'        | 'id'     | 'java.lang.String'
        'List<FinderItem> findAllByIdBetweenAndCodeIsNull(String lower, Long upper, Map args)'           | 'id'     | 'java.lang.String'
        'FinderItem findByIdNotBetweenAndCodeIsNull(Long lower, Map args)'                              | 'id'     | 'java.util.Map'
        'Long countByIdNotBetweenAndCodeIsNull(Long lower, Map args)'                                   | 'id'     | 'java.util.Map'
        'List<FinderItem> findAllByAgeBetween(Integer lower, long upper)'                               | 'age'    | 'long'
        'List<FinderItem> findAllByAgeBetween(Integer lower, Long upper)'                               | 'age'    | 'java.lang.Long'
        'List<FinderItem> findAllByAgeBetween(long lower, Integer upper)'                               | 'age'    | 'long'
        'List<FinderItem> findAllByAge(long age)'                                                       | 'age'    | 'long'
        'List<FinderItem> findAllByCodeIsNullAndAge(String age)'                                         | 'age'    | 'java.lang.String'
        'List<FinderItem> findAllByAgeBetweenAndCode(Integer low, Integer high, Integer code)'            | 'code'   | 'java.lang.Integer'
        'List<FinderItem> findAllByCode(List<String> codes)'                                             | 'code'   | 'java.util.List'
        'List<FinderItem> findAllByCodeInListAndAge(List<String> codes, String age)'                      | 'age'    | 'java.lang.String'
        'List<FinderItem> findAllByCodeIsNullAndAgeNotInRange(Integer age)'                              | 'age'    | 'java.lang.Integer'
        'List<FinderItem> findAllByAgeNotInRangeAndCode(Integer age, String code)'                       | 'age'    | 'java.lang.Integer'
        'FinderItem findByCodeIsNullAndAgeNotInRange(Integer age)'                                      | 'age'    | 'java.lang.Integer'
        'Long countByCodeIsNullAndAgeNotInRange(Integer age)'                                           | 'age'    | 'java.lang.Integer'
        'List<FinderItem> findAllByCodeIsNullAndAgeNotInRange(List<Integer> ages)'                       | 'age'    | 'java.util.List'
    }

    void 'identity bounds use a declared String identifier type for #operator'() {
        given:
        def loader = new GroovyClassLoader()
        String source = """
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
@Entity
class StringIdentityBoundsRecord {
    String id
    String title
}
@Service(StringIdentityBoundsRecord)
interface StringIdentityBoundsService {
    List<StringIdentityBoundsRecord> findAllById${operator}AndTitleIsNull(String lower, %s upper, Map args)
}
"""

        when:
        loader.parseClass(String.format(source, 'String'))

        then:
        noExceptionThrown()

        when:
        loader.parseClass(String.format(source, 'Long'))

        then:
        def exception = thrown(MultipleCompilationErrorsException)
        exception.message.contains('The property [id] has type [java.lang.String]')
        exception.message.contains('not compatible with the argument type [java.lang.Long]')

        cleanup:
        loader.close()

        where:
        operator << ['Between', 'NotBetween']
    }

    void 'identity bounds use an inherited mapped String identifier for #operator'() {
        given:
        def loader = new GroovyClassLoader()
        String source = """
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
@Entity
class InheritedIdentityBoundsParent {
    String code
    static mapping = {
        id name: 'code', generator: 'assigned'
    }
}
@Entity
class InheritedIdentityBoundsRecord extends InheritedIdentityBoundsParent {
    String title
}
@Service(InheritedIdentityBoundsRecord)
interface InheritedIdentityBoundsService {
    List<InheritedIdentityBoundsRecord> findAllById${operator}(String lower, %s upper)
}
"""

        when:
        loader.parseClass(String.format(source, 'String'))

        then:
        noExceptionThrown()

        when:
        loader.parseClass(String.format(source, 'Long'))

        then:
        def exception = thrown(MultipleCompilationErrorsException)
        exception.message.contains('The property [id] has type [java.lang.String]')
        exception.message.contains('not compatible with the argument type [java.lang.Long]')

        cleanup:
        loader.close()

        where:
        operator << ['Between', 'NotBetween']
    }

    void 'service compiles against a separately compiled entity with #scenario'() {
        given:
        def domainLoader = new GroovyClassLoader(getClass().classLoader,
                new CompilerConfiguration(targetDirectory: temporaryDirectory))
        domainLoader.parseClass("""
import grails.gorm.annotation.Entity
@Entity
class CompiledFinderParent {
    String code
    static mapping = $mapping
}
""")
        domainLoader.close()
        def serviceLoader = new GroovyClassLoader(getClass().classLoader)
        serviceLoader.addClasspath(temporaryDirectory.absolutePath)

        when:
        serviceLoader.parseClass("""
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
$child
@Service($domain)
interface CompiledFinderService {
    List<$domain> findAllById($type id)
    List<$domain> findAllByIdBetween($type lower, $type upper)
    List<$domain> findAllByIdNotBetween($type lower, $type upper)
}
""")

        then:
        noExceptionThrown()

        cleanup:
        serviceLoader.close()

        where:
        scenario                | mapping                                    | type     | domain                | child
        'a zero-arg closure'    | "{ -> table 'compiled_finder' }"           | 'Long'   | 'CompiledFinderParent' | ''
        'a named identity'      | "{ id name: 'code', generator: 'assigned' }" | 'String' | 'CompiledFinderParent' | ''
        'an inherited identity' | "{ id name: 'code', generator: 'assigned' }" | 'String' | 'CompiledFinderChild'  | '@Entity class CompiledFinderChild extends CompiledFinderParent {}'
    }

    void 'compound finder recognizes an inherited property before accessors are generated'() {
        given:
        def loader = new GroovyClassLoader(getClass().classLoader)

        when:
        loader.parseClass('''
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
@Entity class FinderPublication { String title }
@Entity class FinderBook extends FinderPublication { String author }
@Service(FinderBook) interface PublicationFinderService {
    FinderBook findByIdAndTitleIsNotNull(Long id)
}
''')

        then:
        noExceptionThrown()

        cleanup:
        loader.close()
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
        exception.message.contains('Not enough arguments for property')
        !exception.message.contains('ArrayIndexOutOfBoundsException')

        cleanup:
        loader.close()

        where:
        signature << [
            'List<FinderItem> findAllByAgeNotBetweenAndScoreIsNull(Map args)',
            'List<FinderItem> findAllByAgeNotBetweenAndScoreIsNull()',
            'List<FinderItem> findAllByScoreIsNullAndAgeNotBetween(Map args)',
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
    @Issue('https://github.com/apache/grails-core/pull/17365#discussion_r4941185406')
    void 'single-expression range finder #signature rejects effective extra arguments at compilation'() {
        given:
        def loader = new GroovyClassLoader()

        when:
        loader.parseClass("""
import grails.gorm.annotation.Entity
import grails.gorm.services.Service
@Entity
class FinderItem {
    Integer age
    FinderAuthor author
}
@Entity
class FinderAuthor {
    String name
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
        exception.message.contains('@Join or extra arguments')
        exception.message.contains('Use Between with two bounds for query options or @Join')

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
            'FinderItemView findByAgeInRange(Range<Integer> ages, Map args)',
            '@grails.gorm.services.Join("author") List<FinderItem> findAllByAgeInRange(Range<Integer> ages)',
            '@grails.gorm.services.Join("author") List<FinderItem> listByAgeInRange(IntRange ages)',
            '@grails.gorm.services.Join("author") FinderItem findByAgeInRange(Range<Integer> ages)',
            '@grails.gorm.services.Join("author") FinderItem getByAgeInRange(Range<Integer> ages)',
            '@grails.gorm.services.Join("author") Long countByAgeInRange(Range<Integer> ages)',
            '@grails.gorm.services.Join("author") FinderItem[] findAllByAgeInRange(Range<Integer> ages)',
            '@grails.gorm.services.Join("author") List<FinderItemView> findAllByAgeInRange(Range<Integer> ages)',
            '@grails.gorm.services.Join("author") FinderItemView findByAgeInRange(Range<Integer> ages)',
            '@grails.gorm.services.Join("author") List<FinderItem> findAllByAgeInRange(Range<Integer> ages, Map args)',
            'List<FinderItem> findAllByAgeInRange(Range<Integer> ages, String extra)',
            'List<FinderItem> findAllByAgeNotInRange(Range<Integer> ages, Map args)',
            '@grails.gorm.services.Join("author") List<FinderItem> findAllByAgeNotInRange(Range<Integer> ages)'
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
interface DynamicOptionsFinderService {

    List<FinderRecord> findAllByCodeLike(String code, def options)
    List<FinderRecord> listByCodeLike(String code, def options)
    List<FinderRecord> findAllByCodeLikeAndCreatorIsNull(String code, def options)
}

@Service(FinderRecord)
interface ObjectOptionsFinderService {

    List<FinderRecord> findAllByCodeLike(String code, Object options)
}

@Service(FinderRecord)
interface FinderRecordService {

    List<FinderRecord> findAllByIdBetweenAndCreatorIsNull(Long lower, long upper, Map args)
    List<FinderRecord> findAllByIdNotBetweenAndCreatorIsNull(long lower, Long upper, Map args)

    FinderRecord findById(Long id)
    FinderRecord findByIdAndCreatorNotIsNull(Long id)
    FinderRecord getByIdAndCreatorNotIsNull(Long id)
    FinderRecord findOneByIdAndCreatorNotIsNull(Long id)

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
    List<FinderRecord> findAllByAgeBetween(Integer lower, int upper)
    List<FinderRecord> findAllByAgeBetween(Integer age)
    List<FinderRecord> findAllByCodeAndAgeBetween(String code, Integer low, Integer high, Map args)
    List<FinderRecord> findAllByAgeInRangeAndCode(Range<Integer> ages, String code)
    List<FinderRecord> findAllByAgeInRangeAndCode(Range<Integer> ages, String code, Map args)
    List<FinderRecord> findAllByAgeNotBetweenAndCode(Integer lower, Integer upper, String code, Map args)
    List<FinderRecord> findAllByCodeAndAgeNotBetween(String code, Integer lower, Integer upper, Map args)
    List<FinderRecord> findAllByAgeNotBetweenOrCode(Integer lower, Integer upper, String code, Map args)
    List<FinderRecord> findAllByCreatorIsNullAndAgeNotInRange(Range<Integer> ages)
    List<FinderRecord> findAllByAgeNotInRangeAndCode(Range<Integer> ages, String code, Map args)
    FinderRecord findByAgeNotInRangeAndCode(Range<Integer> ages, String code)
    Long countByCreatorIsNullAndAgeNotInRange(Range<Integer> ages)
}

@Entity
class JoinedFinderRecord {

    String code
    JoinedFinderAuthor author
    Map attributes
}

@Entity
class JoinedFinderAuthor {

    String name
}

@Service(JoinedFinderRecord)
interface JoinedFinderService {

    @Join('author')
    List<JoinedFinderRecord> findAllByAttributes(Map attributes)

    @Join('author')
    JoinedFinderRecord findByAttributes(Map attributes)

    @Join('author')
    List<JoinedFinderRecord> findAllByAttributes(Map attributes, Map options)

    @Join('author')
    List<JoinedFinderRecord> findAllByCodeInList(List<String> codes, Map args)

    @Join('author')
    List<JoinedFinderRecord> listByCodeInList(List<String> codes, Map options)

    @Join('author')
    List<JoinedFinderRecord> findAllByCodeNotInList(List<String> codes, Map args)
}
