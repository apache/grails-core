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

import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.function.Supplier

import com.fasterxml.jackson.annotation.JsonInclude
import grails.gorm.annotation.Entity
import java.sql.ResultSet

import org.hibernate.Session
import org.hibernate.jdbc.Work
import spock.lang.Issue
import spock.lang.Specification

import tools.jackson.databind.DefaultTyping
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator

import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.context.support.GenericApplicationContext

import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory

/**
 * The session factory of an application writes and reads a property stored as JSON with the application's
 * {@code JsonMapper}: the only or primary {@code JsonMapper} bean, or else Spring Boot's {@code jacksonJsonMapper}.
 * The mappers are told apart by the member they write the property {@code unitWidth} as, in the column and in a path:
 * <pre>
 * JsonMapper beans                                          | member
 * ----------------------------------------------------------|-----------
 * none                                                      | unitWidth
 * one                                                       | unit_width
 * two, one of them primary                                  | unit_width
 * two, none primary, one of them named jacksonJsonMapper    | UnitWidth
 * two, none primary, none named jacksonJsonMapper           | unitWidth
 * </pre>
 */
@Issue('https://github.com/apache/grails-core/issues/14594')
class H5JsonApplicationMapperSpec extends Specification {

    private static final List<String> MEMBERS = ['unitWidth', 'unit_width', 'UnitWidth']

    private GenericApplicationContext context
    private HibernateDatastore datastore

    void cleanup() {
        datastore?.destroy()
        context?.close()
    }

    private static JsonMapper named(String strategy) {
        JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies."$strategy").build()
    }

    private static void register(GenericApplicationContext context, String name, JsonMapper mapper, boolean primary = false) {
        context.registerBean(name, JsonMapper, { -> mapper } as Supplier<JsonMapper>,
                { BeanDefinition definition -> definition.primary = primary } as BeanDefinitionCustomizer)
    }

    /**
     * The datastore of an application: its connection source factory has the application context, as the one Grails
     * defines as a bean.
     */
    private HibernateDatastore datastoreWith(Closure<?> beans) {
        context = new GenericApplicationContext()
        beans.call(context)
        context.refresh()
        HibernateConnectionSourceFactory factory = new HibernateConnectionSourceFactory(H5JsonMapperItem)
        factory.applicationContext = context
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'dataSource.url'     : "jdbc:h2:mem:h5JsonMapper${UUID.randomUUID()};LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate': 'create-drop',
        ]), factory)
    }

    private List<Object> nativeRow(String sql) {
        List<Object> values = []
        Session session = datastore.sessionFactory.openSession()
        try {
            session.doWork({ connection ->
                connection.createStatement().withCloseable {
                    ResultSet rs = it.executeQuery(sql)
                    assert rs.next()
                    for (int i = 1; i <= rs.metaData.columnCount; i++) {
                        values << rs.getString(i)
                    }
                }
            } as Work)
        } finally {
            session.close()
        }
        values
    }

    private static H5JsonMapperItem saved(Map<String, Object> properties) {
        H5JsonMapperItem.withTransaction {
            new H5JsonMapperItem([name: 'item'] + properties).save(flush: true, failOnError: true)
        }
    }

    private static H5JsonMapperItem load(Serializable id) {
        H5JsonMapperItem.withNewSession { H5JsonMapperItem.get(id) }
    }

    private static List<String> matching(List<String> paths) {
        paths.findAll { String path ->
            H5JsonMapperItem.withNewSession {
                H5JsonMapperItem.withCriteria { path == 'attributes.none' ? isNull(path) : eq(path, 1.5d) }
            }
        }
    }

    void 'a JSON property is written and read with #description'() {
        given:
        datastoreWith(beans)

        when:
        H5JsonMapperItem item = saved(dimensions: new H5JsonMapperSize(unitWidth: 1.5))

        then: 'the column holds the member as the mapper wrote it'
        MEMBERS.findAll { nativeRow("select (dimensions).\"${it}\" from h5json_mapper_item")[0] != null } == [member]

        and: 'the value reads back, and a path names that member'
        load(item.id).dimensions.unitWidth == 1.5d
        matching(MEMBERS.collect { "dimensions.$it".toString() }) == ["dimensions.$member".toString()]

        where:
        description                                                          | beans                                                                                                                                          || member
        'its own mapper without a JsonMapper bean'                           | { GenericApplicationContext c -> }                                                                                                             || 'unitWidth'
        'the only JsonMapper bean'                                           | { GenericApplicationContext c -> register(c, 'jsonMapper', named('SNAKE_CASE')) }                                                              || 'unit_width'
        'the primary one of two JsonMapper beans'                            | { GenericApplicationContext c -> register(c, 'other', named('UPPER_CAMEL_CASE')); register(c, 'jsonMapper', named('SNAKE_CASE'), true) }       || 'unit_width'
        'Spring Boot\'s of two JsonMapper beans of which none is primary'    | { GenericApplicationContext c -> register(c, 'jacksonJsonMapper', named('UPPER_CAMEL_CASE')); register(c, 'jsonMapper', named('SNAKE_CASE')) } || 'UnitWidth'
        'its own mapper with two JsonMapper beans, none primary nor Boot\'s' | { GenericApplicationContext c -> register(c, 'other', named('UPPER_CAMEL_CASE')); register(c, 'jsonMapper', named('SNAKE_CASE')) }             || 'unitWidth'
    }

    void 'the JsonMapper is looked up when the first value is written, so that one the application defines after the session factory is used'() {
        given:
        datastoreWith { GenericApplicationContext c -> }

        when:
        register(context, 'jsonMapper', named('SNAKE_CASE'))
        saved(dimensions: new H5JsonMapperSize(unitWidth: 1.5))

        then:
        matching(MEMBERS.collect { "dimensions.$it".toString() }) == ['dimensions.unit_width']
    }

    void 'with #setting, #description'() {
        given:
        datastoreWith { GenericApplicationContext c -> if (mapper != null) { register(c, 'jsonMapper', mapper()) } }
        H5JsonMapperItem item = saved(properties)

        when:
        H5JsonMapperItem loaded = load(item.id)

        then:
        nativeRow("select cast(${property} as varchar) from h5json_mapper_item")[0] == stored
        comparable(loaded[property]) == expected
        matching(['dimensions.unitWidth', 'dimensions[1].unitWidth', 'attributes.none']) == paths

        where:
        setting              | mapper    | description                                                           | properties                                                         | property     || stored                                                                              | expected                                | paths
        'its own mapper'     | null      | 'a member that is null is stored'                                     | [attributes: [a: 1, none: null]]                                   | 'attributes' || '{"a":1,"none":null}'                                                               | [a: 1, none: null]                      | ['attributes.none']
        'non-null inclusion' | NON_NULL  | 'a member that is null is left out, and a path to it finds no value'  | [attributes: [a: 1, none: null]]                                   | 'attributes' || '{"a":1}'                                                                           | [a: 1]                                  | ['attributes.none']
        'a date format'      | DATE_ONLY | 'a date keeps only its day'                                           | [dimensions: new H5JsonMapperSize(unitWidth: 1.5, measuredAt: AT)] | 'dimensions' || '{"measuredAt":"2023-11-14","unitWidth":1.5}'                                       | [unitWidth: 1.5d, measuredAt: MIDNIGHT] | ['dimensions.unitWidth', 'attributes.none']
        'default typing'     | TYPING    | 'the document holds the class, so a path to a member goes through it' | [dimensions: new H5JsonMapperSize(unitWidth: 1.5)]                 | 'dimensions' || "[\"${H5JsonMapperSize.name}\",{\"measuredAt\":null,\"unitWidth\":1.5}]".toString() | [unitWidth: 1.5d, measuredAt: null]     | ['dimensions[1].unitWidth', 'attributes.none']
    }

    void 'with #setting, setting a member to null in place #outcome'() {
        given:
        datastoreWith { GenericApplicationContext c -> if (mapper != null) { register(c, 'jsonMapper', mapper()) } }
        H5JsonMapperItem item = saved(attributes: [a: 1])

        when:
        H5JsonMapperItem.withTransaction {
            H5JsonMapperItem.get(item.id).attributes.none = null
        }
        H5JsonMapperItem loaded = load(item.id)

        then:
        loaded.version == version
        loaded.attributes == stored

        where:
        setting              | mapper   || version | stored             | outcome
        'its own mapper'     | null     || 1       | [a: 1, none: null] | 'is a change, which updates the entity'
        'non-null inclusion' | NON_NULL || 0       | [a: 1]             | 'writes the same document, so the entity is not updated'
    }

    /**
     * A size compared by its properties, as its class has no equals method.
     */
    private static Object comparable(Object value) {
        value instanceof H5JsonMapperSize ? [unitWidth: value.unitWidth, measuredAt: value.measuredAt] : value
    }

    private static final Date AT = new Date(1_700_000_000_000L)

    private static final Date MIDNIGHT = Date.from(LocalDate.of(2023, 11, 14).atStartOfDay(ZoneOffset.UTC).toInstant())

    private static final Closure<JsonMapper> NON_NULL = { ->
        JsonMapper.builder().changeDefaultPropertyInclusion {
            it.withValueInclusion(JsonInclude.Include.NON_NULL).withContentInclusion(JsonInclude.Include.NON_NULL)
        }.build()
    }

    private static final Closure<JsonMapper> DATE_ONLY = { ->
        JsonMapper.builder().defaultDateFormat(new SimpleDateFormat('yyyy-MM-dd').tap { timeZone = TimeZone.getTimeZone('UTC') }).build()
    }

    private static final Closure<JsonMapper> TYPING = { ->
        JsonMapper.builder().activateDefaultTyping(BasicPolymorphicTypeValidator.builder().allowIfBaseType(Object).build(), DefaultTyping.NON_FINAL).build()
    }
}

@Entity
class H5JsonMapperItem {

    String name
    H5JsonMapperSize dimensions
    Map<String, Object> attributes

    static mapping = {
        dimensions type: 'json'
        attributes type: 'json'
    }

    static constraints = {
        dimensions nullable: true
        attributes nullable: true
    }
}

/**
 * A plain class whose property names a naming strategy changes.
 */
class H5JsonMapperSize {

    Double unitWidth
    Date measuredAt
}
