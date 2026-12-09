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
package org.apache.grails.data.hibernate7.core.json

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.tests.DatabaseContainers
import grails.gorm.tests.HibernateGormDatastoreSpec
import org.apache.grails.data.testing.tck.domains.JsonPathChartItem
import org.apache.grails.data.testing.tck.support.JsonPathChart
import org.grails.web.json.JSONObject
import org.hibernate.QueryException
import org.testcontainers.containers.GenericContainer
import spock.lang.Requires
import spock.lang.Shared

/**
 * Criteria on a value inside a property stored as JSON, named by a path such as {@code attributes.value},
 * {@code tags[0]} or {@code author.profile.city}, on H2, PostgreSQL and MySQL. The behaviour chart of the criteria is
 * {@link JsonPathChart} of grails-datamapping-tck, which {@code JsonPathChartSpec} replays on H2, as on Hibernate 5 and
 * the in-memory datastore, and this specification on PostgreSQL and MySQL.
 */
class JsonPathQuerySpec extends HibernateGormDatastoreSpec {

    static final List<String> DATABASES = ['H2', 'PostgreSQL', 'MySQL']

    @Shared Object h2Config

    void setupSpec() {
        manager.registerDomainClasses(H7JsonQueryProduct, H7JsonQueryAuthor, H7JsonQueryMessage, JsonPathChartItem)
        h2Config = manager.grailsConfig
    }

    void cleanup() {
        // the next feature runs on H2 unless it says otherwise
        manager.grailsConfig = h2Config
    }

    @Requires({ HibernateGormDatastoreSpec.isDockerAvailable() })
    void "on #db, #row.criterion matches #expected"() {
        given:
        useDatabase(db)
        JsonPathChart.save()

        expect: 'a criteria query, a detached criteria and a where query list and count the documents of the chart'
        JsonPathChart.withCriteria(row) == expected
        JsonPathChart.countWithCriteria(row) == expected.size()
        JsonPathChart.detached(row) == expected
        JsonPathChart.countDetached(row) == expected.size()
        row.where == null || JsonPathChart.where(row) == expected

        where:
        [db, row] << [['PostgreSQL', 'MySQL'], JsonPathChart.ROWS].combinations()
        expected = JsonPathChart.expected(row, db == 'PostgreSQL' ? JsonPathChart.HIBERNATE7_POSTGRESQL : JsonPathChart.HIBERNATE7_MYSQL)
    }

    @Requires({ data.db == 'H2' || HibernateGormDatastoreSpec.isDockerAvailable() })
    void "on #db, members of nested objects and elements of arrays are compared"() {
        given:
        useDatabase(db)
        save([[name: 'first', tags: ['new', 'sale'],
               attributes: [dimensions: [width: 10, unit: 'cm'], lines: [[code: 'a'], [code: 'b']]]],
              [name: 'second', tags: ['old'],
               attributes: [dimensions: [width: 20, unit: 'mm'], lines: [[code: 'b']]]]])

        expect:
        names(H7JsonQueryProduct.withCriteria { eq 'attributes.dimensions.width', 10 }) == ['first']
        names(H7JsonQueryProduct.withCriteria { gt 'attributes.dimensions.width', 10 }) == ['second']
        names(H7JsonQueryProduct.withCriteria { eq 'attributes.dimensions.unit', 'mm' }) == ['second']
        names(H7JsonQueryProduct.withCriteria { isNull 'attributes.dimensions' }) == ['first', 'second']
        names(H7JsonQueryProduct.withCriteria { eq 'tags[0]', 'new' }) == ['first']
        names(H7JsonQueryProduct.withCriteria { eq 'tags[1]', 'sale' }) == ['first']
        names(H7JsonQueryProduct.withCriteria { isNull 'tags[1]' }) == ['second']
        names(H7JsonQueryProduct.withCriteria { eq 'attributes.lines[1].code', 'b' }) == ['first']
        names(H7JsonQueryProduct.withCriteria { eq 'attributes.lines[0].code', 'b' }) == ['second']
        names(H7JsonQueryProduct.withCriteria { isNull 'attributes.lines[1]' }) == ['first', 'second']

        where:
        db << DATABASES
    }

    @Requires({ data.db == 'H2' || HibernateGormDatastoreSpec.isDockerAvailable() })
    void "on #db, a json property of an associated entity is compared through the association"() {
        given: 'authors with a profile, one of them mentored by another'
        useDatabase(db)
        H7JsonQueryAuthor oslo = new H7JsonQueryAuthor(name: 'oslo', profile: [city: 'Oslo', visits: 3]).save(flush: true, failOnError: true)
        H7JsonQueryAuthor rome = new H7JsonQueryAuthor(name: 'rome', profile: [city: 'Rome'], mentor: oslo).save(flush: true, failOnError: true)
        H7JsonQueryAuthor nowhere = new H7JsonQueryAuthor(name: 'nowhere').save(flush: true, failOnError: true)
        new H7JsonQueryProduct(name: 'by oslo', author: oslo).save(flush: true, failOnError: true)
        new H7JsonQueryProduct(name: 'by rome', author: rome).save(flush: true, failOnError: true)
        new H7JsonQueryProduct(name: 'by nowhere', author: nowhere).save(flush: true, failOnError: true)
        new H7JsonQueryProduct(name: 'anonymous').save(flush: true, failOnError: true)

        expect: 'a dotted association path joins the associations and reads the json property of the last one'
        names(H7JsonQueryProduct.withCriteria { eq 'author.profile.city', 'Oslo' }) == ['by oslo']
        names(H7JsonQueryProduct.withCriteria { gt 'author.profile.visits', 2 }) == ['by oslo']
        names(H7JsonQueryProduct.withCriteria { eq 'author.mentor.profile.city', 'Oslo' }) == ['by rome']
        H7JsonQueryProduct.createCriteria().count { eq 'author.profile.city', 'Rome' } == 1

        and: 'the associations are joined with an inner join, so a product without an author does not match isNull'
        names(H7JsonQueryProduct.withCriteria { isNull 'author.profile.city' }) == ['by nowhere']

        and: 'inside an association block the path starts at the associated entity'
        names(H7JsonQueryProduct.withCriteria { author { eq 'profile.city', 'Rome' } }) == ['by rome']
        names(H7JsonQueryProduct.withCriteria { author { mentor { eq 'profile.city', 'Oslo' } } }) == ['by rome']
        names(H7JsonQueryProduct.withCriteria { author { isNotNull 'profile.city'; eq 'name', 'oslo' } }) == ['by oslo']

        and: 'a detached criteria and a where query read the same path'
        names(new DetachedCriteria(H7JsonQueryProduct).build { eq 'author.profile.city', 'Oslo' }.list()) == ['by oslo']
        names(H7JsonQueryProduct.where { author { eq 'profile.city', 'Rome' } }.list()) == ['by rome']
        H7JsonQueryProduct.where { eq 'author.profile.city', 'Rome' }.count() == 1

        where:
        db << DATABASES
    }

    @Requires({ data.db == 'H2' || HibernateGormDatastoreSpec.isDockerAvailable() })
    void "on #db, a query with criteria on a json path is paged, counted and read as a single result"() {
        given:
        useDatabase(db)
        save((1..5).collect { int rank -> [name: "product ${rank}".toString(), attributes: [rank: rank, color: rank % 2 ? 'red' : 'blue']] })

        when:
        def page = H7JsonQueryProduct.createCriteria().list(max: 2, offset: 1) {
            gt 'attributes.rank', 1
            order 'name'
        }

        then:
        page*.name == ['product 3', 'product 4']
        page.totalCount == 4

        expect:
        new DetachedCriteria(H7JsonQueryProduct).build { eq 'attributes.color', 'red' }.list(max: 1, offset: 1, sort: 'name')*.name == ['product 3']
        H7JsonQueryProduct.where { eq 'attributes.color', 'blue' }.count() == 2
        H7JsonQueryProduct.createCriteria().get { eq 'attributes.rank', 4 }.name == 'product 4'
        H7JsonQueryProduct.where { eq 'attributes.rank', 5 }.get().name == 'product 5'
        H7JsonQueryProduct.where { eq 'attributes.color', 'red'; lt 'attributes.rank', 3 }.list()*.name == ['product 1']
        names(H7JsonQueryProduct.where { or { eq 'attributes.rank', 1; eq 'attributes.rank', 2 } }.list()) == ['product 1', 'product 2']
        names(H7JsonQueryProduct.withCriteria {
            inList 'id', new DetachedCriteria(H7JsonQueryProduct).build { ge 'attributes.rank', 4 }.property('id')
        }) == ['product 4', 'product 5']

        where:
        db << DATABASES
    }

    @Requires({ data.db == 'H2' || HibernateGormDatastoreSpec.isDockerAvailable() })
    void "on #db, #path reads what the json path language of the database finds"() {
        given: 'a path that indexes a text, names a member of the elements of an array, or has two indexes in a row'
        useDatabase(db)
        save([[name: 'document', attributes: [color: 'red', lines: [[code: 'a'], [code: 'b']], grid: [[1, 2], [3, 4]]]]])

        expect:
        names(H7JsonQueryProduct.withCriteria { isNotNull path }) == matches

        where:
        db           | path                    || matches
        'H2'         | 'attributes.color[0]'   || []
        'PostgreSQL' | 'attributes.color[0]'   || ['document']
        'MySQL'      | 'attributes.color[0]'   || ['document']
        'H2'         | 'attributes.lines.code' || []
        'PostgreSQL' | 'attributes.lines.code' || ['document']
        'MySQL'      | 'attributes.lines.code' || []
        'PostgreSQL' | 'attributes.grid[1][0]' || ['document']
        'MySQL'      | 'attributes.grid[1][0]' || ['document']
    }

    void "on H2, a path with two indexes in a row cannot be emulated"() {
        given:
        save([[name: 'document', attributes: [grid: [[1, 2], [3, 4]]]]])

        when:
        H7JsonQueryProduct.withCriteria { eq 'attributes.grid[1][0]', 3 }

        then:
        QueryException e = thrown()
        e.message.contains('$.grid[1][0]')
    }

    @Requires({ data.db == 'H2' || HibernateGormDatastoreSpec.isDockerAvailable() })
    void "on #db, a query sorts by the text at a json path"() {
        given:
        useDatabase(db)
        H7JsonQueryAuthor oslo = new H7JsonQueryAuthor(name: 'oslo', profile: [city: 'Oslo']).save(flush: true, failOnError: true)
        H7JsonQueryAuthor bergen = new H7JsonQueryAuthor(name: 'bergen', profile: [city: 'Bergen']).save(flush: true, failOnError: true)
        save([[name: 'a', attributes: [color: 'red', size: 9]],
              [name: 'b', attributes: [color: 'blue', size: 10]],
              [name: 'c', attributes: [color: 'green', size: 100]]])
        new H7JsonQueryProduct(name: 'by oslo', author: oslo).save(flush: true, failOnError: true)
        new H7JsonQueryProduct(name: 'by bergen', author: bergen).save(flush: true, failOnError: true)

        expect: 'a criteria query and a detached criteria sort by the scalar as text, numbers too'
        H7JsonQueryProduct.withCriteria { isNotNull 'attributes.color'; order 'attributes.color' }*.name == ['b', 'c', 'a']
        H7JsonQueryProduct.withCriteria { isNotNull 'attributes.color'; order 'attributes.color', 'desc' }*.name == ['a', 'c', 'b']
        H7JsonQueryProduct.withCriteria { isNotNull 'attributes.size'; order 'attributes.size' }*.name == ['b', 'c', 'a']
        new DetachedCriteria(H7JsonQueryProduct).build { isNotNull 'attributes.color' }.sort('attributes.color').list()*.name == ['b', 'c', 'a']

        and: 'a sort through an association joins it with a left join, as for any property of the association'
        H7JsonQueryProduct.withCriteria { isNotNull 'author'; order 'author.profile.city' }*.name == ['by bergen', 'by oslo']
        H7JsonQueryProduct.createCriteria().list(max: 10) { order 'author.profile.city', 'desc'; order 'name' }.totalCount == 5

        where:
        db << DATABASES
    }

    void "the sort argument of list does not name a path into a json property"() {
        given:
        save([[name: 'a', attributes: [color: 'red']]])

        when:
        H7JsonQueryProduct.createCriteria().list(sort: 'attributes.color') { isNotNull 'attributes.color' }

        then:
        IllegalArgumentException e = thrown()
        e.message == 'Invalid sort property'
    }

    @Requires({ data.db == 'H2' || HibernateGormDatastoreSpec.isDockerAvailable() })
    void "on #db, a member whose name is not a plain name is compared and cannot leave the json path"() {
        given:
        useDatabase(db)
        save([[name: 'odd', attributes: ['unit-price': 5, 'say "hi"': 'yes', "it's": 'ok', 'a b': 'space', '$': 'dollar',
                                         "x') or 1=1 --": 'evil', 'back\\slash': 'slash', 'ünï': 'unicode']],
              [name: 'plain', attributes: [other: 'value']]])

        expect:
        names(H7JsonQueryProduct.withCriteria { eq 'attributes.unit-price', 5 }) == matching
        names(H7JsonQueryProduct.withCriteria { eq 'attributes.say "hi"', 'yes' }) == matching
        names(H7JsonQueryProduct.withCriteria { eq "attributes.it's", 'ok' }) == matching
        names(H7JsonQueryProduct.withCriteria { eq 'attributes.a b', 'space' }) == matching
        names(H7JsonQueryProduct.withCriteria { eq 'attributes.$', 'dollar' }) == matching
        names(H7JsonQueryProduct.withCriteria { eq "attributes.x') or 1=1 --", 'evil' }) == matching
        names(H7JsonQueryProduct.withCriteria { eq 'attributes.back\\slash', 'slash' }) == matching
        names(H7JsonQueryProduct.withCriteria { eq 'attributes.ünï', 'unicode' }) == matching

        and: 'the name reaches the database inside the json path only, so it never matches a document without the member'
        names(H7JsonQueryProduct.withCriteria { isNull "attributes.x') or 1=1 --" }) == (['plain'] + (matching ? [] : ['odd'])).sort()

        where: 'the emulation of json_value on H2 reads a quoted member name with its quotes, and finds no such member'
        db           | matching
        'H2'         | []
        'PostgreSQL' | ['odd']
        'MySQL'      | ['odd']
    }

    @Requires({ data.db == 'H2' || HibernateGormDatastoreSpec.isDockerAvailable() })
    void "on #db, a property of a plain class and a JSONObject property are compared by a path"() {
        given:
        useDatabase(db)
        new H7JsonQueryProduct(name: 'wide', dimensions: new H7JsonQueryDimensions(width: 10, height: 2.5)).save(flush: true, failOnError: true)
        new H7JsonQueryProduct(name: 'narrow', dimensions: new H7JsonQueryDimensions(width: 1, height: 2.5)).save(flush: true, failOnError: true)
        new H7JsonQueryMessage(name: 'red', payload: new JSONObject('{"color":"red","size":3,"nested":{"x":1}}')).save(flush: true, failOnError: true)
        new H7JsonQueryMessage(name: 'blue', payload: new JSONObject('{"color":"blue","size":4}')).save(flush: true, failOnError: true)
        new H7JsonQueryMessage(name: 'empty').save(flush: true, failOnError: true)
        List<List<String>> wherePaths = [
                names(H7JsonQueryProduct.where { dimensions.width > 1 }.list()),
                names(H7JsonQueryMessage.where { payload.color == 'red' }.list()),
                names(H7JsonQueryMessage.where { payload.nested.x == 1 }.list()),
        ]

        expect:
        names(H7JsonQueryProduct.withCriteria { eq 'dimensions.width', 10 }) == ['wide']
        names(H7JsonQueryProduct.withCriteria { between 'dimensions.width', 1, 5 }) == ['narrow']
        names(H7JsonQueryProduct.withCriteria { eq 'dimensions.height', 2.5 }) == ['narrow', 'wide']
        names(H7JsonQueryMessage.withCriteria { eq 'payload.color', 'red' }) == ['red']
        names(H7JsonQueryMessage.withCriteria { ge 'payload.size', 4 }) == ['blue']
        names(H7JsonQueryMessage.withCriteria { eq 'payload.nested.x', 1 }) == ['red']
        names(H7JsonQueryMessage.withCriteria { isNull 'payload.color' }) == ['empty']
        names(H7JsonQueryMessage.where { inList 'payload.color', ['blue', 'green'] }.list()) == ['blue']

        and: 'in the syntax of a where query, which is compiled outside the conditions Spock rewrites'
        wherePaths == [['wide'], ['red'], ['red']]

        where:
        db << DATABASES
    }

    @Requires({ data.db == 'H2' || HibernateGormDatastoreSpec.isDockerAvailable() })
    void "on #db, the whole json property is null or not"() {
        given:
        useDatabase(db)
        save([[name: 'with', attributes: [color: 'red']], [name: 'empty', attributes: [:]], [name: 'without', attributes: null]])

        expect:
        names(H7JsonQueryProduct.withCriteria { isNull 'attributes' }) == ['without']
        names(H7JsonQueryProduct.withCriteria { isNotNull 'attributes' }) == ['empty', 'with']
        names(H7JsonQueryProduct.where { isNotNull 'attributes'; isNull 'attributes.color' }.list()) == ['empty']

        where:
        db << DATABASES
    }

    void "a text value is compared ignoring case and matched by a regular expression"() {
        given:
        JsonPathChart.save()

        expect:
        JsonPathChart.names(JsonPathChartItem.withCriteria { eq 'attributes.v', 'RED', [ignoreCase: true] }) == ['capitalized text', 'text']
        JsonPathChart.names(JsonPathChartItem.withCriteria { eq 'attributes.v', 3, [ignoreCase: true] }) ==
                ['integer', 'integral decimal', 'numeric text', 'spaced number']
        JsonPathChart.names(JsonPathChartItem.withCriteria { rlike 'attributes.v', '^r.d$' }) == ['text']
    }

    void "#criterion on a json path is rejected, as it has no meaning for a scalar"() {
        given:
        JsonPathChart.save()

        when:
        JsonPathChartItem.withCriteria(criteria)

        then:
        thrown(UnsupportedOperationException)

        where:
        criterion                     | criteria
        'eqProperty'                  | { eqProperty 'attributes.v', 'name' }
        'eqProperty with another one' | { eqProperty 'name', 'attributes.v' }
        'sizeEq'                      | { sizeEq 'attributes.v', 1 }
        'isEmpty'                     | { isEmpty 'attributes.v' }
        'in a subquery'               | { inList 'attributes.v', new DetachedCriteria(JsonPathChartItem).property('name') }
    }

    private void useDatabase(String db) {
        GenericContainer container = db == 'PostgreSQL' ? DatabaseContainers.POSTGRES : db == 'MySQL' ? DatabaseContainers.MYSQL : null
        if (container == null) {
            return
        }
        DatabaseContainers.start(container)
        manager.destroy()
        manager.grailsConfig = [
                'dataSource.url'            : container.jdbcUrl,
                'dataSource.driverClassName': container.driverClassName,
                'dataSource.username'       : container.username,
                'dataSource.password'       : container.password,
                'dataSource.dbCreate'       : 'create-drop'
        ]
        manager.setup(this.class)
    }

    private static void save(List<Map<String, Object>> documents) {
        documents.each { Map<String, Object> document ->
            new H7JsonQueryProduct(document).save(flush: true, failOnError: true)
        }
    }

    private static List<String> names(List<?> results) {
        results*.name.sort() as List<String>
    }
}

@Entity
class H7JsonQueryProduct {
    String name
    Map<String, Object> attributes
    List<String> tags
    H7JsonQueryDimensions dimensions
    H7JsonQueryAuthor author

    static mapping = {
        attributes type: 'json'
        tags type: 'json'
        dimensions type: 'json'
    }
    static constraints = {
        attributes nullable: true
        tags nullable: true
        dimensions nullable: true
        author nullable: true
    }
}

@Entity
class H7JsonQueryAuthor {
    String name
    Map<String, Object> profile
    H7JsonQueryAuthor mentor

    static mapping = {
        profile type: 'json'
    }
    static constraints = {
        profile nullable: true
        mentor nullable: true
    }
}

@Entity
class H7JsonQueryMessage {
    String name
    JSONObject payload

    static constraints = {
        payload nullable: true
    }
}

class H7JsonQueryDimensions {
    BigDecimal width
    BigDecimal height
}
