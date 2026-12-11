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
package org.apache.grails.data.simple.json

import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.function.Supplier

import com.fasterxml.jackson.annotation.JsonInclude
import spock.lang.Issue
import spock.lang.Specification

import tools.jackson.databind.DefaultTyping
import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator

import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.context.support.GenericApplicationContext

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import grails.gorm.multitenancy.Tenants
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.mapping.config.Settings
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.resolvers.SystemPropertyTenantResolver
import org.grails.datastore.mapping.simple.SimpleMapDatastore

/**
 * The in-memory datastore of an application writes and reads a property stored as JSON with the application's
 * {@code JsonMapper}: the only or primary {@code JsonMapper} bean, or else Spring Boot's {@code jacksonJsonMapper}.
 * The mappers are told apart by the member they write the property {@code unitWidth} as, which a path names:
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
class SimpleJsonApplicationMapperSpec extends Specification {

    private static final List<String> MEMBERS = ['unitWidth', 'unit_width', 'UnitWidth']

    private GenericApplicationContext context

    void cleanup() {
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
     * The datastore as a bean of an application context, as a unit test that mocks domain classes defines it, with a
     * second connection.
     */
    private SimpleMapDatastore datastoreBean(Closure<?> beans) {
        context = new GenericApplicationContext()
        beans.call(context)
        context.registerBean('grailsDatastore', SimpleMapDatastore, { ->
            new SimpleMapDatastore(DatastoreUtils.createPropertyResolver([:]), ['other'], SimpleJsonMapperItem, SimpleJsonMapperOther)
        } as Supplier<SimpleMapDatastore>)
        context.refresh()
        context.getBean(SimpleMapDatastore)
    }

    private static SimpleJsonMapperItem saved(Map<String, Object> properties) {
        SimpleJsonMapperItem item = new SimpleJsonMapperItem([name: 'item'] + properties)
        SimpleJsonMapperItem.withNewSession { item.save(flush: true, failOnError: true) }
        item
    }

    private static SimpleJsonMapperItem load(Serializable id) {
        SimpleJsonMapperItem.withNewSession { SimpleJsonMapperItem.get(id) }
    }

    private static List<String> matchingMembers(Class<?> entity) {
        MEMBERS.findAll { String member ->
            entity.withNewSession { entity.withCriteria { eq "dimensions.${member}", 1.5 } }
        }
    }

    void 'the datastore of an application writes and reads a JSON property with #description'() {
        given:
        datastoreBean(beans)

        when:
        SimpleJsonMapperItem item = saved(dimensions: new SimpleJsonMapperSize(unitWidth: 1.5))
        SimpleJsonMapperOther other = new SimpleJsonMapperOther(dimensions: new SimpleJsonMapperSize(unitWidth: 1.5))
        SimpleJsonMapperOther.withNewSession { other.save(flush: true, failOnError: true) }

        then: 'the value reads back'
        load(item.id).dimensions.unitWidth == 1.5
        SimpleJsonMapperOther.withNewSession { SimpleJsonMapperOther.get(other.id).dimensions.unitWidth } == 1.5

        and: 'a path names the member as the mapper wrote it, on the default connection and on another one'
        matchingMembers(SimpleJsonMapperItem) == [member]
        matchingMembers(SimpleJsonMapperOther) == [member]

        where:
        description                                                          | beans                                                                                                                                          || member
        'its own mapper without a JsonMapper bean'                           | { GenericApplicationContext c -> }                                                                                                             || 'unitWidth'
        'the only JsonMapper bean'                                           | { GenericApplicationContext c -> register(c, 'jsonMapper', named('SNAKE_CASE')) }                                                              || 'unit_width'
        'the primary one of two JsonMapper beans'                            | { GenericApplicationContext c -> register(c, 'other', named('UPPER_CAMEL_CASE')); register(c, 'jsonMapper', named('SNAKE_CASE'), true) }       || 'unit_width'
        'Spring Boot\'s of two JsonMapper beans of which none is primary'    | { GenericApplicationContext c -> register(c, 'jacksonJsonMapper', named('UPPER_CAMEL_CASE')); register(c, 'jsonMapper', named('SNAKE_CASE')) } || 'UnitWidth'
        'its own mapper with two JsonMapper beans, none primary nor Boot\'s' | { GenericApplicationContext c -> register(c, 'other', named('UPPER_CAMEL_CASE')); register(c, 'jsonMapper', named('SNAKE_CASE')) }             || 'unitWidth'
    }

    void 'a datastore that publishes its events to an application context finds the application\'s JsonMapper there'() {
        given:
        context = new GenericApplicationContext()
        register(context, 'jsonMapper', named('SNAKE_CASE'))
        context.refresh()
        SimpleMapDatastore datastore = new SimpleMapDatastore(DatastoreUtils.createPropertyResolver([:]),
                new ConfigurableApplicationContextEventPublisher(context), SimpleJsonMapperItem)

        when:
        SimpleJsonMapperItem item = saved(dimensions: new SimpleJsonMapperSize(unitWidth: 1.5))

        then:
        load(item.id).dimensions.unitWidth == 1.5
        matchingMembers(SimpleJsonMapperItem) == ['unit_width']

        cleanup:
        datastore?.close()
    }

    void 'the datastore of a schema added for a tenant writes and reads with the application\'s JsonMapper'() {
        given:
        context = new GenericApplicationContext()
        register(context, 'jsonMapper', named('SNAKE_CASE'))
        context.registerBean('grailsDatastore', SimpleMapDatastore, { ->
            new SimpleMapDatastore(DatastoreUtils.createPropertyResolver([
                    (Settings.SETTING_MULTI_TENANCY_MODE)   : MultiTenancySettings.MultiTenancyMode.SCHEMA,
                    (Settings.SETTING_MULTI_TENANT_RESOLVER): new SystemPropertyTenantResolver()
            ]), [ConnectionSource.DEFAULT], SimpleJsonMapperTenantItem)
        } as Supplier<SimpleMapDatastore>)
        context.refresh()
        context.getBean(SimpleMapDatastore).addTenantForSchema('tenantA')

        when:
        Tenants.withId('tenantA') {
            new SimpleJsonMapperTenantItem(dimensions: new SimpleJsonMapperSize(unitWidth: 1.5)).save(flush: true, failOnError: true)
        }

        then:
        Tenants.withId('tenantA') { SimpleJsonMapperTenantItem.list()*.dimensions*.unitWidth } == [1.5d]
        MEMBERS.findAll { String member ->
            Tenants.withId('tenantA') { SimpleJsonMapperTenantItem.withCriteria { eq "dimensions.${member}", 1.5 } }
        } == ['unit_width']
    }

    void 'the JsonMapper is looked up when the first value is written, so that one the application defines after the datastore is used'() {
        given:
        SimpleMapDatastore datastore = datastoreBean { GenericApplicationContext c -> }

        when:
        register(context, 'jsonMapper', named('SNAKE_CASE'))
        saved(dimensions: new SimpleJsonMapperSize(unitWidth: 1.5))

        then:
        datastore != null
        matchingMembers(SimpleJsonMapperItem) == ['unit_width']
    }

    void 'with #setting, #description'() {
        given:
        datastoreBean { GenericApplicationContext c -> if (mapper != null) { register(c, 'jsonMapper', mapper()) } }
        SimpleJsonMapperItem item = saved(properties)

        when:
        SimpleJsonMapperItem loaded = load(item.id)

        then:
        comparable(loaded[property]) == expected
        MEMBERS.collect { "dimensions.$it".toString() }.plus(['dimensions[1].unitWidth', 'attributes.none']).findAll { String path ->
            SimpleJsonMapperItem.withNewSession {
                SimpleJsonMapperItem.withCriteria { path == 'attributes.none' ? isNull(path) : eq(path, 1.5) }
            }
        } == matching

        where:
        setting              | mapper    | description                                                           | properties                                                             | property     || expected                               | matching
        'its own mapper'     | null      | 'a member that is null is stored'                                     | [attributes: [a: 1, none: null]]                                       | 'attributes' || [a: 1, none: null]                     | ['attributes.none']
        'non-null inclusion' | NON_NULL  | 'a member that is null is left out, and a path to it finds no value'  | [attributes: [a: 1, none: null]]                                       | 'attributes' || [a: 1]                                 | ['attributes.none']
        'a date format'      | DATE_ONLY | 'a date keeps only its day'                                           | [dimensions: new SimpleJsonMapperSize(unitWidth: 1.5, measuredAt: AT)] | 'dimensions' || [unitWidth: 1.5, measuredAt: MIDNIGHT] | ['dimensions.unitWidth', 'attributes.none']
        'default typing'     | TYPING    | 'the document holds the class, so a path to a member goes through it' | [dimensions: new SimpleJsonMapperSize(unitWidth: 1.5)]                 | 'dimensions' || [unitWidth: 1.5, measuredAt: null]     | ['dimensions[1].unitWidth', 'attributes.none']
    }

    void 'with #setting, setting a member to null in place #outcome'() {
        given:
        datastoreBean { GenericApplicationContext c -> if (mapper != null) { register(c, 'jsonMapper', mapper()) } }
        SimpleJsonMapperItem item = saved(attributes: [a: 1])

        when:
        List<String> state = SimpleJsonMapperItem.withNewSession { session ->
            SimpleJsonMapperItem loaded = SimpleJsonMapperItem.get(item.id)
            loaded.attributes.none = null
            loaded.save()
            List<String> names = loaded.dirtyPropertyNames
            session.flush()
            names
        }

        then: 'the property is listed as changed when the save writes another document'
        state == (changed ? ['attributes'] : [])
        load(item.id).attributes == stored

        where:
        setting              | mapper   || changed | stored             | outcome
        'its own mapper'     | null     || true    | [a: 1, none: null] | 'is a change'
        'non-null inclusion' | NON_NULL || false   | [a: 1]             | 'writes the same document, so it is no change'
    }

    /**
     * A size compared by its properties, as its class has no equals method.
     */
    private static Object comparable(Object value) {
        value instanceof SimpleJsonMapperSize ? [unitWidth: value.unitWidth, measuredAt: value.measuredAt] : value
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
class SimpleJsonMapperItem {

    String name
    SimpleJsonMapperSize dimensions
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

@Entity
class SimpleJsonMapperTenantItem implements MultiTenant<SimpleJsonMapperTenantItem> {

    SimpleJsonMapperSize dimensions

    static mapping = {
        dimensions type: 'json'
    }
}

@Entity
class SimpleJsonMapperOther {

    SimpleJsonMapperSize dimensions

    static mapping = {
        datasource 'other'
        dimensions type: 'json'
    }
}
