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
package org.grails.orm.hibernate

import grails.gorm.annotation.Entity
import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.cfg.Settings

/**
 * {@code uniqueNulls} in {@code grails.gorm.default.mapping} selects how a {@code unique} constraint that names no
 * reading reads a {@code null} in its key, and a constraint that names one keeps it.
 */
class UniqueNullsDefaultMappingSpec extends Specification {

    @Unroll
    void 'a default mapping with uniqueNulls #reading makes a second (en, null) a duplicate: #duplicate'() {
        given:
        Map config = [
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'dataSource.url'            : "jdbc:h2:mem:uniqueNullsDefaultMapping${reading};LOCK_TIMEOUT=10000".toString()
        ]
        if (reading != null) {
            String defaultReading = reading
            config['grails.gorm.default.mapping'] = { uniqueNulls defaultReading }
        }
        HibernateDatastore datastore = new HibernateDatastore(
                DatastoreUtils.createPropertyResolver(config), DefaultedLanguage, WildcardLanguage)
        DefaultedLanguage.withNewTransaction {
            new DefaultedLanguage(language: 'en', country: null).save(validate: false, flush: true)
            new DefaultedLanguage(language: 'fr', country: 'FR').save(validate: false, flush: true)
            new WildcardLanguage(language: 'fr', country: 'FR').save(validate: false, flush: true)
        }

        expect: 'the default decides the constraint without a reading'
        DefaultedLanguage.withNewTransaction { !new DefaultedLanguage(language: 'en', country: null).validate() } == duplicate
        DefaultedLanguage.withNewTransaction { !new DefaultedLanguage(language: 'fr', country: null).validate() } == wildcardMatch

        and: 'a constraint that names wildcard keeps it'
        WildcardLanguage.withNewTransaction { !new WildcardLanguage(language: 'fr', country: null).validate() }

        cleanup:
        datastore?.close()

        where:
        reading    || duplicate | wildcardMatch
        null       || true      | true
        'wildcard' || true      | true
        'skip'     || false     | false
        'value'    || true      | false
        'database' || false     | false
    }
}

@Entity
class DefaultedLanguage {
    String language
    String country

    static constraints = {
        language unique: 'country'
        country nullable: true
    }
}

@Entity
class WildcardLanguage {
    String language
    String country

    static constraints = {
        language unique: [group: 'country', nulls: 'wildcard']
        country nullable: true
    }
}
