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

package org.apache.grails.data.testing.tck.tests

import spock.lang.IgnoreIf
import spock.lang.Issue
import spock.lang.Unroll

import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.apache.grails.data.testing.tck.domains.UniqueNullKeyDatabase
import org.apache.grails.data.testing.tck.domains.UniqueNullKeyDefault
import org.apache.grails.data.testing.tck.domains.UniqueNullKeyInherited
import org.apache.grails.data.testing.tck.domains.UniqueNullKeyInheritedSkip
import org.apache.grails.data.testing.tck.domains.UniqueNullKeyMapped
import org.apache.grails.data.testing.tck.domains.UniqueNullKeyMappedSkip
import org.apache.grails.data.testing.tck.domains.UniqueNullKeyNamedProperty
import org.apache.grails.data.testing.tck.domains.UniqueNullKeySkip
import org.apache.grails.data.testing.tck.domains.UniqueNullKeyValue
import org.apache.grails.data.testing.tck.domains.UniqueNullKeyWildcard
import org.grails.datastore.mapping.config.UniqueNulls

/**
 * How the {@code unique} constraint reads a {@code null} in a composite key, per reading: the same rows and the same
 * probes against a language whose constraint asks for each reading, one that asks for none, which reads wildcard, and
 * one whose mapping selects the reading with {@code uniqueNulls}, which a reading of the constraint overrides. A
 * subclass that inherits the constraint reads with its own mapping, and a property named {@code uniqueNulls} is still a
 * property. A reading that follows the database is checked against the reading the datastore says its database has.
 *
 * The simple in-memory datastore of the TCK does not register the {@code unique} constraint, so this specification
 * does not run there; {@code UniqueConstraintSpec} of {@code grails-datamapping-core-test} covers it.
 */
@IgnoreIf({ Boolean.getBoolean('simple.gorm.suite') })
@Issue('https://github.com/apache/grails-core/issues/14503')
class UniqueConstraintNullsSpec extends GrailsDataTckSpec {

    void setupSpec() {
        manager.registerDomainClasses(UniqueNullKeyWildcard, UniqueNullKeySkip, UniqueNullKeyValue, UniqueNullKeyDatabase, UniqueNullKeyDefault,
                UniqueNullKeyMapped, UniqueNullKeyMappedSkip, UniqueNullKeyInherited, UniqueNullKeyInheritedSkip, UniqueNullKeyNamedProperty)
    }

    @Unroll
    void 'with the #reading reading, the probe (#language, #country) conflicts: #conflicts'() {
        given: 'the rows a key may have, saved without validation since some of them conflict under some readings'
        [['en', 'US'], ['en', null], [null, 'US'], [null, null]].each { String l, String c ->
            domain.newInstance(language: l, country: c).save(validate: false, flush: true)
        }

        expect:
        !domain.newInstance(language: language, country: country).validate() == conflicts

        where:
        reading    | domain                | language | country || conflicts
        'default'  | UniqueNullKeyDefault  | 'en'     | 'US'    || true
        'default'  | UniqueNullKeyDefault  | 'en'     | null    || true
        'default'  | UniqueNullKeyDefault  | 'en'     | 'FR'    || false
        'default'  | UniqueNullKeyDefault  | null     | 'US'    || false
        'default'  | UniqueNullKeyDefault  | null     | null    || false
        'default'  | UniqueNullKeyDefault  | 'fr'     | null    || false
        'wildcard' | UniqueNullKeyWildcard | 'en'     | 'US'    || true
        'wildcard' | UniqueNullKeyWildcard | 'en'     | null    || true
        'wildcard' | UniqueNullKeyWildcard | 'en'     | 'FR'    || false
        'wildcard' | UniqueNullKeyWildcard | null     | 'US'    || false
        'wildcard' | UniqueNullKeyWildcard | null     | null    || false
        'wildcard' | UniqueNullKeyWildcard | 'fr'     | null    || false
        'skip'     | UniqueNullKeySkip     | 'en'     | 'US'    || true
        'skip'     | UniqueNullKeySkip     | 'en'     | null    || false
        'skip'     | UniqueNullKeySkip     | 'en'     | 'FR'    || false
        'skip'     | UniqueNullKeySkip     | null     | 'US'    || false
        'skip'     | UniqueNullKeySkip     | null     | null    || false
        'skip'     | UniqueNullKeySkip     | 'fr'     | null    || false
        'value'    | UniqueNullKeyValue    | 'en'     | 'US'    || true
        'value'    | UniqueNullKeyValue    | 'en'     | null    || true
        'value'    | UniqueNullKeyValue    | 'en'     | 'FR'    || false
        'value'    | UniqueNullKeyValue    | null     | 'US'    || true
        'value'    | UniqueNullKeyValue    | null     | null    || true
        'value'    | UniqueNullKeyValue    | 'fr'     | null    || false
        'mapped'   | UniqueNullKeyMapped   | 'en'     | 'US'    || true
        'mapped'   | UniqueNullKeyMapped   | 'en'     | null    || true
        'mapped'   | UniqueNullKeyMapped   | 'en'     | 'FR'    || false
        'mapped'   | UniqueNullKeyMapped   | null     | 'US'    || true
        'mapped'   | UniqueNullKeyMapped   | null     | null    || true
        'mapped'   | UniqueNullKeyMapped   | 'fr'     | null    || false
        'overridden' | UniqueNullKeyMappedSkip | 'en' | 'US'    || true
        'overridden' | UniqueNullKeyMappedSkip | 'en' | null    || false
        'overridden' | UniqueNullKeyMappedSkip | 'en' | 'FR'    || false
        'overridden' | UniqueNullKeyMappedSkip | null | 'US'    || false
        'overridden' | UniqueNullKeyMappedSkip | null | null    || false
        'overridden' | UniqueNullKeyMappedSkip | 'fr' | null    || false
    }

    @Unroll
    void 'an inherited constraint reads a null in either property of the key with the reading of the validated class: (#language, #country) of #domain.simpleName conflicts: #conflicts'() {
        given: 'rows of the subclass with a null in each property of the key'
        new UniqueNullKeyInheritedSkip(language: 'en', country: null).save(validate: false, flush: true)
        new UniqueNullKeyInheritedSkip(language: null, country: 'US').save(validate: false, flush: true)

        expect: 'the subclass maps skip and its superclass value, for the constrained property and the group alike'
        !domain.newInstance(language: language, country: country).validate() == conflicts

        where:
        domain                     | language | country || conflicts
        UniqueNullKeyInheritedSkip | 'en'     | null    || false
        UniqueNullKeyInheritedSkip | null     | 'US'    || false
        UniqueNullKeyInherited     | 'en'     | null    || true
        UniqueNullKeyInherited     | null     | 'US'    || true
    }

    void 'a property named uniqueNulls is constrained as any other property, beside the reading the mapping names'() {
        given:
        new UniqueNullKeyNamedProperty(language: 'en', country: null, uniqueNulls: 'yes').save(flush: true, failOnError: true)

        expect: 'the mapping selects skip, so a second (en, null) is no duplicate'
        new UniqueNullKeyNamedProperty(language: 'en', country: null).validate()

        and: 'the constraints of the property apply'
        new UniqueNullKeyNamedProperty(language: 'fr', country: null, uniqueNulls: null).validate()
        !new UniqueNullKeyNamedProperty(language: 'fr', country: null, uniqueNulls: 'too long').validate(['uniqueNulls'])
    }

    @Unroll
    void 'a constraint that asks for the database reading follows it for the probe (#language, #country)'() {
        given:
        UniqueNulls databaseReading = manager.session.datastore.databaseUniqueNulls
        boolean entirelyNullExempt = manager.session.datastore.entirelyNullKeyExempt
        [['en', 'US'], ['en', null], [null, 'US'], [null, null]].each { String l, String c ->
            UniqueNullKeyDatabase.newInstance(language: l, country: c).save(validate: false, flush: true)
        }

        expect: 'the datastore answers SKIP or VALUE, and the constraint reads the same'
        databaseReading in [UniqueNulls.SKIP, UniqueNulls.VALUE]
        !new UniqueNullKeyDatabase(language: language, country: country).validate() ==
                (databaseReading == UniqueNulls.VALUE
                        ? ((language == null && country == null && entirelyNullExempt) ? skipConflicts : valueConflicts)
                        : skipConflicts)

        where:
        language | country || valueConflicts | skipConflicts
        'en'     | 'US'    || true           | true
        'en'     | null    || true           | false
        'en'     | 'FR'    || false          | false
        null     | 'US'    || true           | false
        null     | null    || true           | false
        'fr'     | null    || false          | false
    }
}
