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
package grails.gorm.tests.json

import org.hibernate.resource.jdbc.spi.StatementInspector
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.web.json.JSONObject

/**
 * Criteria on a value inside a property stored as JSON, named by a path such as {@code attributes.color}.
 *
 * <p>The behaviour chart stores one document for each kind of value at the path {@code attributes.v} and gives
 * the documents each criterion matches. The documents and the chart are plain lists and maps, so that another
 * datastore can store the same documents and replay the same chart. A subclass that overrides
 * {@link #configuration()} replays every feature against another database.</p>
 */
@Issue('https://github.com/apache/grails-core/issues/14594')
class H5JsonPathCriteriaSpec extends Specification {

    /**
     * One document for each kind of value at {@code attributes.v}, by the name of its instance.
     */
    static final List<Map<String, Object>> CHART_DOCUMENTS = [
            [name: 'text', attributes: [v: 'red']],
            [name: 'upper', attributes: [v: 'Red']],
            [name: 'integer', attributes: [v: 3]],
            [name: 'decimal', attributes: [v: 3.5]],
            [name: 'whole', attributes: [v: 3.0]],
            [name: 'boolean', attributes: [v: true]],
            [name: 'null', attributes: [v: null]],
            [name: 'missing', attributes: [w: 1]],
            [name: 'object', attributes: [v: [a: 1]]],
            [name: 'array', attributes: [v: [1, 2]]],
            [name: 'numericText', attributes: [v: '3']],
            [name: 'noDocument', attributes: null],
    ].asImmutable()

    /**
     * The documents of the other features, by the name of their instance.
     */
    static final List<Map<String, Object>> DOCUMENTS = [
            [name     : 'first',
             attributes: [spec   : [weight: 2, unit: 'kg'], lines: [[code: 'a'], [code: 'b']], grid: [[1, 2], [3, 4]],
                          'say "hi"': 'quote', 'back\\slash': 'backslash', "a')b": 'paren', 'unit-price': 5,
                          'with space': 'space', "x' or '1'='1": 'injection', 'größe': 'umlaut'],
             tags      : ['new', 'sale'], width: 2, object: '{"a":1,"b":{"c":"d"}}', city: 'Oslo', lat: 1.5],
            [name     : 'second',
             attributes: [spec: [weight: 5], lines: [[code: 'c']], grid: [[5]]],
             tags      : ['old'], width: 1, object: '{"a":2}', city: 'Rome', lat: 2.5],
            [name: 'third'],
    ].asImmutable()

    @Shared
    SqlCapture sqlCapture = new SqlCapture()

    @Shared
    HibernateDatastore datastore

    void setupSpec() {
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(configuration() + [
                'hibernate.session_factory.statement_inspector': sqlCapture,
        ]), H5JsonPathItem, H5JsonPathDocument, H5JsonPathAuthor, H5JsonPathTextColumn)
        H5JsonPathItem.withNewTransaction {
            CHART_DOCUMENTS.each { Map<String, Object> document ->
                new H5JsonPathItem(document).save(failOnError: true)
            }
            DOCUMENTS.each { Map<String, Object> document ->
                H5JsonPathAuthor author = document.city ? new H5JsonPathAuthor(name: document.name, profile: [city: document.city]).save(failOnError: true) : null
                new H5JsonPathDocument(
                        name: document.name,
                        attributes: document.attributes,
                        tags: document.tags,
                        dimensions: document.width == null ? null : new H5JsonPathSize(width: document.width as BigDecimal),
                        jsonObject: document.object == null ? null : new JSONObject((String) document.object),
                        author: author,
                        address: new H5JsonPathAddress(street: document.name, geo: document.lat == null ? null : [lat: document.lat]),
                ).save(failOnError: true)
                new H5JsonPathTextColumn(name: document.name, attributes: document.attributes).save(failOnError: true)
            }
            H5JsonPathItem.withSession { it.flush() }
        }
    }

    void cleanupSpec() {
        datastore?.close()
    }

    /**
     * The configuration of the datastore: an H2 database here, another database in a subclass.
     */
    protected Map<String, Object> configuration() {
        [
                'dataSource.url'        : 'jdbc:h2:mem:h5JsonPathCriteriaSpec;LOCK_TIMEOUT=10000',
                'dataSource.dbCreate'   : 'create-drop',
                'hibernate.hbm2ddl.auto': 'create',
        ]
    }

    void "#operator #arguments on attributes.v matches #expected"() {
        expect: 'the criteria builder'
        names(H5JsonPathItem.withNewSession {
            H5JsonPathItem.createCriteria().list {
                delegate."${operator}"('attributes.v', *arguments)
            }
        }) == expected

        and: 'a detached criteria'
        names(H5JsonPathItem.withNewSession {
            new DetachedCriteria(H5JsonPathItem)."${operator}"('attributes.v', *arguments).list()
        }) == expected

        where:
        operator    | arguments        || expected
        'eq'        | ['red']          || ['text']
        'eq'        | ['Red']          || ['upper']
        'eq'        | [3]              || ['integer', 'numericText', 'whole']
        'eq'        | [3L]             || ['integer', 'numericText', 'whole']
        'eq'        | [3.0]            || ['integer', 'numericText', 'whole']
        'eq'        | [3.5]            || ['decimal']
        'eq'        | [3.5f]           || ['decimal']
        'eq'        | ['3']            || ['integer', 'numericText']
        'eq'        | ['3.0']          || ['whole']
        'eq'        | [true]           || ['boolean']
        'eq'        | ['true']         || ['boolean']
        'eq'        | [false]          || []
        'eq'        | [0]              || []
        'eq'        | ['{"a":1}']      || []
        'eq'        | ['[1,2]']        || []
        'eq'        | [null]           || []
        'ne'        | ['red']          || ['boolean', 'decimal', 'integer', 'numericText', 'upper', 'whole']
        'ne'        | [3]              || ['decimal']
        'gt'        | [3]              || ['decimal']
        'ge'        | [3]              || ['decimal', 'integer', 'numericText', 'whole']
        'lt'        | [3.5]            || ['integer', 'numericText', 'whole']
        'le'        | [3.5]            || ['decimal', 'integer', 'numericText', 'whole']
        'gt'        | [-1]             || ['decimal', 'integer', 'numericText', 'whole']
        'gt'        | ['q']            || ['boolean', 'text']
        'lt'        | ['S']            || ['decimal', 'integer', 'numericText', 'upper', 'whole']
        'between'   | [3, 3.5]         || ['decimal', 'integer', 'numericText', 'whole']
        'between'   | ['r', 'u']       || ['boolean', 'text']
        'in'        | [[3, 'red']]     || ['integer', 'numericText', 'text', 'whole']
        'in'        | [['Red', true]]  || ['boolean', 'upper']
        'in'        | [[]]             || []
        'like'      | ['re%']          || ['text']
        'like'      | ['R%']           || ['upper']
        'like'      | ['3%']           || ['decimal', 'integer', 'numericText', 'whole']
        'like'      | ['_']            || ['integer', 'numericText']
        'ilike'     | ['RE%']          || ['text', 'upper']
        'isNull'    | []               || ['array', 'missing', 'noDocument', 'null', 'object']
        'isNotNull' | []               || ['boolean', 'decimal', 'integer', 'numericText', 'text', 'upper', 'whole']
    }

    void "#junction on attributes.v matches #expected"() {
        expect:
        names(H5JsonPathItem.withNewSession { H5JsonPathItem.createCriteria().list(criteria) }) == expected
        names(H5JsonPathItem.withNewSession { new DetachedCriteria(H5JsonPathItem).build(criteria).list() }) == expected

        where:
        junction                                     | criteria                                                                       || expected
        'not eq'                                     | { not { eq('attributes.v', 'red') } }                                          || ['boolean', 'decimal', 'integer', 'numericText', 'upper', 'whole']
        'not isNull'                                 | { not { isNull('attributes.v') } }                                             || ['boolean', 'decimal', 'integer', 'numericText', 'text', 'upper', 'whole']
        'or of eq and isNull'                        | { or { eq('attributes.v', 'red'); isNull('attributes.v') } }                   || ['array', 'missing', 'noDocument', 'null', 'object', 'text']
        'and of ge and lt'                           | { and { ge('attributes.v', 3); lt('attributes.v', 3.5) } }                     || ['integer', 'numericText', 'whole']
        'or of a path and an ordinary property'      | { or { eq('attributes.v', 'red'); eq('name', 'decimal') } }                    || ['decimal', 'text']
        'a path and an ordinary property'            | { ge('attributes.v', 3); ne('name', 'whole') }                                 || ['decimal', 'integer', 'numericText']
        'not of an or, unknown for a text compared with a number' | { not { or { eq('attributes.v', 3); eq('attributes.v', 'red') } } } || ['decimal']
    }

    void "a criterion on #path matches #expected"() {
        expect:
        names(H5JsonPathDocument.withNewSession {
            H5JsonPathDocument.createCriteria().list { delegate."${operator}"(path, *arguments) }
        }) == expected
        names(H5JsonPathDocument.withNewSession {
            new DetachedCriteria(H5JsonPathDocument)."${operator}"(path, *arguments).list()
        }) == expected

        where:
        path                         | operator | arguments || expected
        'attributes.spec.weight'     | 'eq'     | [2]       || ['first']
        'attributes.spec.weight'     | 'gt'     | [2]       || ['second']
        'attributes.spec.unit'       | 'eq'     | ['kg']    || ['first']
        'attributes.spec.unit'       | 'isNull' | []        || ['second', 'third']
        'attributes.lines[1].code'   | 'eq'     | ['b']     || ['first']
        'attributes.lines[0].code'   | 'in'     | [['a', 'c']] || ['first', 'second']
        'attributes.lines[5].code'   | 'isNull' | []        || ['first', 'second', 'third']
        'attributes.grid[1][0]'      | 'eq'     | [3]       || ['first']
        'attributes.grid[0]'         | 'isNull' | []        || ['first', 'second', 'third']
        'tags[0]'                    | 'eq'     | ['new']   || ['first']
        'tags[0]'                    | 'ne'     | ['new']   || ['second']
        'tags[1]'                    | 'isNull' | []        || ['second', 'third']
        'dimensions.width'           | 'gt'     | [1]       || ['first']
        'dimensions.width'           | 'eq'     | [1]       || ['second']
        'dimensions.height'          | 'isNull' | []        || ['first', 'second', 'third']
        'jsonObject.a'               | 'eq'     | [2]       || ['second']
        'jsonObject.b.c'             | 'eq'     | ['d']     || ['first']
        'address.geo.lat'            | 'eq'     | [2.5]     || ['second']
        'address.geo.lat'            | 'lt'     | [2]       || ['first']
    }

    void "a member named #member is read, and its name cannot reach the SQL around it"() {
        expect:
        names(H5JsonPathDocument.withNewSession {
            H5JsonPathDocument.createCriteria().list { eq("attributes.${member}".toString(), value) }
        }) == expected
        names(H5JsonPathDocument.withNewSession {
            new DetachedCriteria(H5JsonPathDocument).eq("attributes.${member}".toString(), value).list()
        }) == expected

        where:
        member                       | value       || expected
        'say "hi"'                   | 'quote'     || ['first']
        'back\\slash'                | 'backslash' || ['first']
        "a')b"                       | 'paren'     || ['first']
        'unit-price'                 | 5           || ['first']
        'with space'                 | 'space'     || ['first']
        "x' or '1'='1"               | 'injection' || ['first']
        'größe'                      | 'umlaut'    || ['first']
        "a')) or 1=1 or (('"         | 'paren'     || []
        "spec\" is not null or \"x"  | 'kg'        || []
        "spec' or '1'='1"            | 'kg'        || []
        'spec\\'                     | 'kg'        || []
        "\$.spec"                    | 'kg'        || []
    }

    void "a value is bound, so text that looks like SQL is compared as it is"() {
        expect:
        names(H5JsonPathDocument.withNewSession {
            H5JsonPathDocument.createCriteria().list { eq('attributes.spec.unit', "kg' or '1'='1") }
        }) == []
        names(H5JsonPathDocument.withNewSession {
            H5JsonPathDocument.createCriteria().list { like('attributes.spec.unit', "%') or ('%' = '%") }
        }) == []
    }

    void "a path through an association is read inside an association block"() {
        expect: 'in the criteria builder'
        names(H5JsonPathDocument.withNewSession {
            H5JsonPathDocument.createCriteria().list { author { eq('profile.city', 'Oslo') } }
        }) == ['first']

        and: 'in a detached criteria'
        names(H5JsonPathDocument.withNewSession {
            new DetachedCriteria(H5JsonPathDocument).build { author { eq('profile.city', 'Rome') } }.list()
        }) == ['second']
    }

    void "a path through an association joins it as an ordinary dotted name does: through an alias named like it"() {
        expect: 'with an alias named like the association'
        names(H5JsonPathDocument.withNewSession {
            H5JsonPathDocument.createCriteria().list { createAlias('author', 'author'); eq('author.profile.city', 'Rome') }
        }) == ['second']
        names(H5JsonPathDocument.withNewSession {
            H5JsonPathDocument.createCriteria().list { createAlias('author', 'author'); eq('author.name', 'second') }
        }) == ['second']

        when: 'without one, like an ordinary dotted name'
        H5JsonPathDocument.withNewSession {
            H5JsonPathDocument.createCriteria().list { eq('author.name', 'second') }
        }

        then:
        Exception ordinary = thrown()
        messages(ordinary).any { it.contains('could not resolve property: author.name') }

        when:
        H5JsonPathDocument.withNewSession {
            H5JsonPathDocument.createCriteria().list { eq('author.profile.city', 'Rome') }
        }

        then:
        Exception path = thrown()
        messages(path).any { it.contains('could not resolve property: author.profile') }
    }

    void "the instances a path matches are counted, paged and got by #api"() {
        expect:
        result.call() == expected

        where:
        api                             | result                                                                                                                                                                  || expected
        'createCriteria list paged'     | { names(H5JsonPathDocument.withNewSession { H5JsonPathDocument.createCriteria().list(max: 1, offset: 1) { isNotNull('attributes.spec.weight'); order('name') } }) } || ['second']
        'createCriteria total count'    | { H5JsonPathDocument.withNewSession { H5JsonPathDocument.createCriteria().list(max: 1) { isNotNull('attributes.spec.weight') }.totalCount } }                      || 2
        'createCriteria count'          | { H5JsonPathDocument.withNewSession { H5JsonPathDocument.createCriteria().count { ge('attributes.spec.weight', 2) } } }                                             || 2
        'createCriteria get'            | { H5JsonPathDocument.withNewSession { H5JsonPathDocument.createCriteria().get { eq('tags[0]', 'old') }.name } }                                                     || 'second'
        'withCriteria'                  | { names(H5JsonPathDocument.withNewSession { H5JsonPathDocument.withCriteria { eq('attributes.spec.unit', 'kg') } }) }                                              || ['first']
        'detached criteria count'       | { H5JsonPathDocument.withNewSession { new DetachedCriteria(H5JsonPathDocument).ge('attributes.spec.weight', 2).count() } }                                         || 2
        'detached criteria paged'       | { names(H5JsonPathDocument.withNewSession { new DetachedCriteria(H5JsonPathDocument).isNotNull('attributes.spec.weight').sort('name').list(max: 1, offset: 1) }) } || ['second']
        'detached criteria get'         | { H5JsonPathDocument.withNewSession { new DetachedCriteria(H5JsonPathDocument).eq('tags[0]', 'old').get().name } }                                                 || 'second'
        'where query'                   | { names(H5JsonPathDocument.withNewSession { H5JsonPathDocument.where { eq('attributes.spec.unit', 'kg') }.list() }) }                                              || ['first']
        'where query count'             | { H5JsonPathDocument.withNewSession { H5JsonPathDocument.where { gt('dimensions.width', 0) }.count() } }                                                           || 2
    }

    void "a criterion on a whole property stored as JSON keeps its meaning"() {
        expect:
        names(H5JsonPathDocument.withNewSession { H5JsonPathDocument.createCriteria().list { isNull('attributes') } }) == ['third']
        names(H5JsonPathDocument.withNewSession { H5JsonPathDocument.createCriteria().list { isNotNull('attributes') } }) == ['first', 'second']
        names(H5JsonPathDocument.withNewSession { new DetachedCriteria(H5JsonPathDocument).isNull('tags').list() }) == ['third']
    }

    void "a whole property compared with a value compares the documents as the database compares them"() {
        expect:
        names(H5JsonPathDocument.withNewSession {
            H5JsonPathDocument.createCriteria().list { eq('tags', ['old']) }
        }) == wholeDocumentMatches()[0]
        names(H5JsonPathDocument.withNewSession {
            H5JsonPathDocument.createCriteria().list { eq('attributes', [spec: [weight: 5], lines: [[code: 'c']], grid: [[5]]]) }
        }) == wholeDocumentMatches()[1]
        names(H5JsonPathDocument.withNewSession {
            H5JsonPathDocument.createCriteria().list { eq('attributes', [grid: [[5]], lines: [[code: 'c']], spec: [weight: 5]]) }
        }) == wholeDocumentMatches()[2]
    }

    void "a path into a column whose sqlType the mapping names reads the JSON text in it"() {
        expect:
        names(H5JsonPathTextColumn.withNewSession {
            H5JsonPathTextColumn.createCriteria().list { eq('attributes.spec.weight', 5) }
        }) == ['second']
        names(H5JsonPathTextColumn.withNewSession {
            new DetachedCriteria(H5JsonPathTextColumn).eq('attributes.lines[1].code', 'b').list()
        }) == ['first']
    }

    void "#criterion, which has no meaning for a scalar, is rejected on a path"() {
        when:
        H5JsonPathDocument.withNewSession { query.call() }

        then:
        Exception e = thrown()
        messages(e).any { it.contains(message) }

        where:
        criterion           | query                                                                                                    || message
        'ignoreCase'        | { -> H5JsonPathDocument.createCriteria().list { eq('attributes.spec.unit', 'KG', [ignoreCase: true]) } } || '[ignoreCase] is not supported on the path [attributes.spec.unit]'
        'sizeEq'            | { -> new DetachedCriteria(H5JsonPathDocument).sizeEq('tags[0]', 1).list() }                              || 'A criterion [SizeEquals] is not supported on the path [tags[0]]'
        'rlike'             | { -> new DetachedCriteria(H5JsonPathDocument).rlike('attributes.spec.unit', 'k.*').list() }               || 'A criterion [RLike] is not supported on the path [attributes.spec.unit]'
        'eqProperty'        | { -> new DetachedCriteria(H5JsonPathDocument).eqProperty('attributes.spec.unit', 'name').list() }        || 'A criterion [EqualsProperty] is not supported on the path [attributes.spec.unit]'
    }

    void "the SQL binds the value of #criterion"() {
        when:
        sqlCapture.clear()
        H5JsonPathDocument.withNewSession { H5JsonPathDocument.createCriteria().list(criteria) }
        String where = sqlCapture.statements.find { it.toLowerCase().contains('from h5json_path_document') }

        then:
        !where.contains(literal)
        where.contains('?')

        where:
        criterion             | criteria                                                || literal
        'eq with a text'      | { -> eq('attributes.spec.unit', 'kilogram') }          || 'kilogram'
        'eq with a number'    | { -> eq('attributes.spec.weight', 123456) }            || '123456'
        'like'                | { -> like('attributes.spec.unit', 'kilo%') }           || 'kilo'
    }

    /**
     * The instances an equal criterion on a whole property matches: on a list, on a map with the members in the
     * order they were saved in, and on the same map with its members in another order. H2 compares the JSON text.
     */
    protected List<List<String>> wholeDocumentMatches() {
        [['second'], ['second'], []]
    }

    static List<String> names(Object instances) {
        (instances as List)*.getAt('name').sort() as List<String>
    }

    static List<String> messages(Throwable throwable) {
        List<String> messages = []
        for (Throwable t = throwable; t != null; t = t.cause == t ? null : t.cause) {
            messages << String.valueOf(t.message)
        }
        messages
    }

    static class SqlCapture implements StatementInspector {

        final List<String> statements = Collections.synchronizedList(new ArrayList<String>())

        @Override
        String inspect(String sql) {
            statements.add(sql)
            sql
        }

        void clear() {
            statements.clear()
        }
    }
}

@Entity
class H5JsonPathItem {

    String name
    Map<String, Object> attributes

    static constraints = {
        attributes nullable: true
    }

    static mapping = {
        attributes type: 'json'
    }
}

@Entity
class H5JsonPathDocument {

    String name
    Map<String, Object> attributes
    List<String> tags
    H5JsonPathSize dimensions
    JSONObject jsonObject
    H5JsonPathAuthor author
    H5JsonPathAddress address

    static embedded = ['address']

    static constraints = {
        attributes nullable: true
        tags nullable: true
        dimensions nullable: true
        jsonObject nullable: true
        author nullable: true
    }

    static mapping = {
        attributes type: 'json'
        tags type: 'json'
        dimensions type: 'json'
    }
}

class H5JsonPathSize {
    BigDecimal width
    Integer height
}

class H5JsonPathAddress {

    String street
    Map<String, Object> geo

    static constraints = {
        geo nullable: true
    }

    static mapping = {
        geo type: 'json'
    }
}

@Entity
class H5JsonPathAuthor {

    String name
    Map<String, Object> profile

    static mapping = {
        profile type: 'json'
    }
}

@Entity
class H5JsonPathTextColumn {

    String name
    Map<String, Object> attributes

    static constraints = {
        attributes nullable: true
    }

    static mapping = {
        attributes type: 'json', sqlType: 'text'
    }
}
