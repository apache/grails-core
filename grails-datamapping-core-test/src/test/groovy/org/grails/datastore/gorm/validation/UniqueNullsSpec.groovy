/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.grails.datastore.gorm.validation

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Unroll

import org.springframework.context.support.StaticMessageSource

import grails.gorm.annotation.Entity
import grails.gorm.transactions.Transactional
import org.grails.datastore.gorm.validation.constraints.MappingContextAwareConstraintFactory
import org.grails.datastore.gorm.validation.constraints.builtin.UniqueConstraint
import org.grails.datastore.gorm.validation.constraints.registry.ConstraintRegistry
import org.grails.datastore.gorm.validation.constraints.registry.DefaultValidatorRegistry
import org.grails.datastore.mapping.config.Settings
import org.grails.datastore.mapping.config.UniqueNulls
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.simple.SimpleMapDatastore

/**
 * How the {@code unique} constraint reads a null in the constrained property and in its group, per reading, on the
 * in-memory datastore, which keeps no unique index and so reads nulls as values when the constraint does not say.
 */
@Transactional
class UniqueNullsSpec extends Specification {

    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(
            NullsKeyWildcard,
            NullsKeySkip,
            NullsKeyValue,
            NullsKeyFollowing,
            NullsKeyDefault,
            ArrayKeySource,
            ImportedArrayKey,
            ImportedMapKey,
            MapKeySource,
            NullsFolderWildcard,
            NullsFolderSkip,
            NullsFolderValue,
            NullsSingleProperty,
            NullsSinglePropertyValue,
            NullsSinglePropertyDatabase
    )

    def setup() {
        ConstraintRegistry constraintRegistry = new DefaultValidatorRegistry(
                datastore.mappingContext,
                datastore.connectionSources.defaultConnectionSource.settings
        )
        constraintRegistry.addConstraintFactory(
                new MappingContextAwareConstraintFactory(UniqueConstraint, new StaticMessageSource(), datastore.mappingContext)
        )
        datastore.mappingContext.setValidatorRegistry(constraintRegistry)
    }

    @Unroll
    void 'with the #reading reading the probes of a nullable key conflict as #conflicts'() {
        given: 'the rows a key may have, saved without validation since some of them conflict under some readings'
        [['en', 'US'], ['en', null], [null, 'US'], [null, null]].each { String l, String c ->
            domain.newInstance(language: l, country: c).save(validate: false, flush: true)
        }

        expect:
        PROBES.collect { String l, String c -> !domain.newInstance(language: l, country: c).validate() } == conflicts

        where:
        reading    | domain            || conflicts
        'default'  | NullsKeyDefault   || [true, true, false, false, false, false]
        'wildcard' | NullsKeyWildcard  || [true, true, false, false, false, false]
        'skip'     | NullsKeySkip      || [true, false, false, false, false, false]
        'value'    | NullsKeyValue     || [true, true, false, true, true, false]
        'database' | NullsKeyFollowing || [true, true, false, true, false, false]
    }

    void '#domain.simpleName retains the group and null policy when validating a composite key'() {
        given:
        domain.newInstance(language: 'en', country: 'US').save(flush: true, failOnError: true)

        expect:
        domain.newInstance(language: 'en', country: null).validate()
        domain.newInstance(language: 'en', country: 'GB').validate()

        and:
        def duplicate = domain.newInstance(language: 'en', country: 'US')
        !duplicate.validate()
        duplicate.errors.getFieldError('language').code == 'unique'

        where:
        domain << [ArrayKeySource, ImportedArrayKey, MapKeySource, ImportedMapKey]
    }

    void 'a nullable unique property without a group allows multiple nulls by default, wildcard, and rejects under value'() {
        given:
        new NullsSingleProperty(email: null).save(validate: false, flush: true)
        new NullsSinglePropertyValue(email: null).save(validate: false, flush: true)

        expect: 'the default wildcard reading allows a second null instance'
        new NullsSingleProperty(email: null).validate()

        and: 'explicit value reading rejects a second null instance'
        !new NullsSinglePropertyValue(email: null).validate()
    }

    void 'a unique property without a group that reads the database allows multiple nulls where no index is kept'() {
        given:
        new NullsSinglePropertyDatabase(email: null).save(validate: false, flush: true)

        expect: 'a key that is null in every property is exempt'
        new NullsSinglePropertyDatabase(email: null).validate()
    }

    @Unroll
    void 'with the #reading reading the probes of a folder name grouped by its nullable parent conflict as #conflicts'() {
        given:
        def other = domain.newInstance(name: 'Other').save(failOnError: true, flush: true)
        [['Root', null], ['Root', other]].each { String n, parent ->
            domain.newInstance(name: n, parent: parent).save(validate: false, flush: true)
        }

        expect:
        [['Root', null], ['Root', other], ['Other', null], ['Fresh', null]].collect { String n, parent ->
            !domain.newInstance(name: n, parent: parent).validate()
        } == conflicts

        where:
        reading    | domain              || conflicts
        'wildcard' | NullsFolderWildcard || [true, true, true, false]
        'skip'     | NullsFolderSkip     || [false, true, false, false]
        'value'    | NullsFolderValue    || [true, true, true, false]
    }

    void 'the constraint reports the error on the constrained property'() {
        given:
        new NullsKeyValue(language: 'en').save(validate: false, flush: true)

        when:
        def duplicate = new NullsKeyValue(language: 'en')

        then:
        !duplicate.validate()
        duplicate.errors.getFieldError('language').code == 'unique'
    }

    void 'a datastore without a unique index of its own reads nulls as values for database'() {
        expect:
        datastore.databaseNullKeyStrategy.matchesNull()
    }

    @Unroll
    void 'grails.gorm.default.mapping with uniqueNulls #defaultReading reads a constraint without a reading as #conflicts'() {
        given: 'a datastore whose default mapping selects the reading for every entity'
        SimpleMapDatastore configured = datastoreWithDefaultMapping(defaultReading, NullsKeyDefault, NullsKeyWildcard, NullsKeyMapped)
        NullsKeyDefault.withNewSession {
            [['en', 'US'], ['en', null], [null, 'US'], [null, null]].each { String l, String c ->
                new NullsKeyDefault(language: l, country: c).save(validate: false, flush: true)
            }
        }

        expect:
        NullsKeyDefault.withNewSession {
            PROBES.collect { String l, String c -> !new NullsKeyDefault(language: l, country: c).validate() }
        } == conflicts

        cleanup:
        configured?.close()

        where:
        defaultReading || conflicts
        'wildcard'     || [true, true, false, false, false, false]
        'skip'         || [true, false, false, false, false, false]
        'SKIP'         || [true, false, false, false, false, false]
        'value'        || [true, true, false, true, true, false]
        'database'     || [true, true, false, true, false, false]
    }

    void 'the reading of a constraint and of the mapping of an entity win over grails.gorm.default.mapping'() {
        given: 'a default of skip, a constraint that names wildcard and an entity whose own mapping names value'
        SimpleMapDatastore configured = datastoreWithDefaultMapping('skip', NullsKeyDefault, NullsKeyWildcard, NullsKeyMapped)
        NullsKeyWildcard.withNewSession {
            new NullsKeyWildcard(language: 'en', country: 'US').save(validate: false, flush: true)
            new NullsKeyMapped(language: 'en', country: null).save(validate: false, flush: true)
        }

        expect: 'the constraint keeps wildcard: a null country matches every row'
        NullsKeyWildcard.withNewSession { !new NullsKeyWildcard(language: 'en', country: null).validate() }

        and: 'the entity keeps value: a null country matches the stored null, which skip would accept'
        NullsKeyMapped.withNewSession { !new NullsKeyMapped(language: 'en', country: null).validate() }

        cleanup:
        configured?.close()
    }

    @Unroll
    void 'a subclass that maps skip under a default of value reads (#url, #verb) of #domain.simpleName with its own reading: conflicts #conflicts'() {
        given: 'a default of value, and a subclass that inherits the constraint and maps skip'
        SimpleMapDatastore configured = datastoreWithDefaultMapping('value', NullsRoute, NullsChildRoute)
        NullsChildRoute.withNewSession {
            new NullsChildRoute(url: '/x', verb: null).save(validate: false, flush: true)
            new NullsChildRoute(url: null, verb: 'GET').save(validate: false, flush: true)
        }

        expect: 'the null in the group and the null constrained value are read alike'
        domain.withNewSession { !domain.newInstance(url: url, verb: verb).validate() } == conflicts

        cleanup:
        configured?.close()

        where:
        domain          | url  | verb  || conflicts
        NullsChildRoute | '/x' | null  || false
        NullsChildRoute | null | 'GET' || false
        NullsRoute      | '/x' | null  || true
        NullsRoute      | null | 'GET' || true
    }

    @Unroll
    void 'a subclass held by an association of its parent type is read with its own reading, (#url, #verb) conflicts'() {
        given: 'a default of skip, a subclass that maps value, and an owner that declares the parent type'
        SimpleMapDatastore configured = datastoreWithDefaultMapping('skip', NullsAction, NullsStrictAction, NullsActionOwner)
        NullsStrictAction.withNewSession {
            new NullsStrictAction(url: '/x', verb: null).save(validate: false, flush: true)
            new NullsStrictAction(url: null, verb: 'GET').save(validate: false, flush: true)
        }

        expect: 'the subclass rejects the duplicate when it is validated itself'
        NullsStrictAction.withNewSession { !new NullsStrictAction(url: url, verb: verb).validate() }

        and: 'and when the validation of its owner cascades to it'
        NullsActionOwner.withNewSession {
            !new NullsActionOwner(action: new NullsStrictAction(url: url, verb: verb)).validate()
        }

        cleanup:
        configured?.close()

        where:
        url  | verb
        '/x' | null
        null | 'GET'
    }

    void 'a property named uniqueNulls is constrained as any other property, beside the reading of the default mapping'() {
        given:
        SimpleMapDatastore configured = datastoreWithDefaultMapping('skip', NullsNamedProperty)
        NullsNamedProperty.withNewSession {
            new NullsNamedProperty(language: 'en', country: null, uniqueNulls: 'yes').save(validate: false, flush: true)
        }

        expect: 'the default mapping selects skip, so a second (en, null) is no duplicate'
        NullsNamedProperty.withNewSession { new NullsNamedProperty(language: 'en', country: null).validate() }

        and: 'the constraints of the property apply'
        NullsNamedProperty.withNewSession {
            !new NullsNamedProperty(language: 'fr', country: null, uniqueNulls: 'too long').validate(['uniqueNulls'])
        }

        cleanup:
        configured?.close()
    }

    void 'a default mapping that names no reading is rejected when the mapping is built'() {
        when:
        datastoreWithDefaultMapping('sometimes', NullsKeyDefault)

        then:
        Exception e = thrown()
        rootCause(e).message.contains("'sometimes'")
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cause = e
        while (cause.cause != null && cause.cause != cause) {
            cause = cause.cause
        }
        cause
    }

    private static SimpleMapDatastore datastoreWithDefaultMapping(String reading, Class... classes) {
        Closure defaultMapping = { uniqueNulls reading }
        SimpleMapDatastore configured = new SimpleMapDatastore(
                DatastoreUtils.createPropertyResolver((Settings.SETTING_DEFAULT_MAPPING): defaultMapping),
                ['dataSource'], classes)
        ConstraintRegistry constraintRegistry = new DefaultValidatorRegistry(
                configured.mappingContext,
                configured.connectionSources.defaultConnectionSource.settings
        )
        constraintRegistry.addConstraintFactory(
                new MappingContextAwareConstraintFactory(UniqueConstraint, new StaticMessageSource(), configured.mappingContext)
        )
        configured.mappingContext.setValidatorRegistry(constraintRegistry)
        configured
    }

    @Unroll
    void 'the unique parameter #parameter is #outcome'() {
        when:
        def constraint = new UniqueConstraint(NullsKeyValue, 'language', parameter, new StaticMessageSource())

        then:
        constraint.group == group
        constraint.nulls == nulls
        constraint.constraintParameter

        where:
        parameter                                          || group                 | nulls
        true                                               || []                    | null
        'country'                                          || ['country']           | null
        ['region', 'channel']                              || ['region', 'channel'] | null
        [group: 'country']                                 || ['country']           | null
        ['region', 'channel'] as String[]                  || ['region', 'channel'] | null
        [group: ['region', 'channel'] as String[]]         || ['region', 'channel'] | null
        [group: ['region', 'channel'], nulls: 'skip']      || ['region', 'channel'] | UniqueNulls.SKIP
        [nulls: 'WILDCARD']                                || []                    | UniqueNulls.WILDCARD
        [group: 'country', nulls: UniqueNulls.DATABASE]    || ['country']           | UniqueNulls.DATABASE
        outcome = 'accepted'
    }

    @Unroll
    void 'the unique parameter #parameter is rejected'() {
        when:
        new UniqueConstraint(NullsKeyValue, 'language', parameter, new StaticMessageSource())

        then:
        IllegalArgumentException e = thrown()
        e.message.contains(message)

        where:
        parameter                               || message
        [nulls: 'sometimes']                    || "'sometimes'"
        [group: 'country', null: 'skip']        || "takes a map with a 'group'"
        [group: 7]                              || "takes a map with a 'group'"
        [:]                                     || "takes a map with a 'group'"
    }

    private static final List<List> PROBES = [['en', 'US'], ['en', null], ['en', 'FR'], [null, 'US'], [null, null], ['fr', null]]
}

@Entity
class ArrayKeySource {
    String language
    String country
    static mapping = { uniqueNulls 'skip' }
    static constraints = {
        language unique: (['country'] as String[])
        country nullable: true
    }
}

@Entity
class ImportedArrayKey {
    String language
    String country
    static mapping = { uniqueNulls 'skip' }
    static constraints = { importFrom ArrayKeySource }
}

@Entity
class MapKeySource {
    String language
    String country
    static constraints = {
        language unique: [group: 'country', nulls: 'skip']
        country nullable: true
    }
}

@Entity
class ImportedMapKey {
    String language
    String country
    static constraints = { importFrom MapKeySource }
}

@Entity
class NullsKeyWildcard {

    String language
    String country

    static constraints = {
        language(nullable: true, unique: [group: 'country', nulls: 'wildcard'])
        country(nullable: true)
    }
}

@Entity
class NullsKeySkip {

    String language
    String country

    static constraints = {
        language(nullable: true, unique: [group: 'country', nulls: 'skip'])
        country(nullable: true)
    }
}

@Entity
class NullsKeyValue {

    String language
    String country

    static constraints = {
        language(nullable: true, unique: [group: 'country', nulls: 'value'])
        country(nullable: true)
    }
}

@Entity
class NullsKeyDefault {

    String language
    String country

    static constraints = {
        language(nullable: true, unique: 'country')
        country(nullable: true)
    }
}

@Entity
class NullsKeyMapped {

    String language
    String country

    static constraints = {
        language(nullable: true, unique: 'country')
        country(nullable: true)
    }

    static mapping = {
        uniqueNulls 'value'
    }
}

@Entity
class NullsRoute {

    String url
    String verb

    static constraints = {
        url(nullable: true, unique: 'verb')
        verb(nullable: true)
    }
}

@Entity
class NullsChildRoute extends NullsRoute {

    static mapping = {
        uniqueNulls 'skip'
    }
}

@Entity
class NullsAction {

    String url
    String verb

    static constraints = {
        url(nullable: true, unique: 'verb')
        verb(nullable: true)
    }
}

@Entity
class NullsStrictAction extends NullsAction {

    static mapping = {
        uniqueNulls 'value'
    }
}

@Entity
class NullsActionOwner {

    NullsAction action
}

@Entity
class NullsNamedProperty {

    String language
    String country
    String uniqueNulls

    static constraints = {
        language(unique: 'country')
        country(nullable: true)
        uniqueNulls(nullable: true, maxSize: 5)
    }
}

@Entity
class NullsKeyFollowing {

    String language
    String country

    static constraints = {
        language(nullable: true, unique: [group: 'country', nulls: 'database'])
        country(nullable: true)
    }
}

@Entity
class NullsFolderWildcard {

    String name
    NullsFolderWildcard parent

    static constraints = {
        name(unique: [group: 'parent', nulls: 'wildcard'])
        parent(nullable: true)
    }
}

@Entity
class NullsFolderSkip {

    String name
    NullsFolderSkip parent

    static constraints = {
        name(unique: [group: 'parent', nulls: 'skip'])
        parent(nullable: true)
    }
}

@Entity
class NullsFolderValue {

    String name
    NullsFolderValue parent

    static constraints = {
        name(unique: [group: 'parent', nulls: 'value'])
        parent(nullable: true)
    }
}

@Entity
class NullsSingleProperty {

    String email

    static constraints = {
        email(nullable: true, unique: true)
    }
}

@Entity
class NullsSinglePropertyValue {

    String email

    static constraints = {
        email(nullable: true, unique: [nulls: 'value'])
    }
}

@Entity
class NullsSinglePropertyDatabase {

    String email

    static constraints = {
        email(nullable: true, unique: [nulls: 'database'])
    }
}
