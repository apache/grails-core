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

import grails.gorm.annotation.Entity
import grails.gorm.hibernate.mapping.MappingBuilder
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Mapping
import org.grails.orm.hibernate.cfg.PropertyConfig
import org.grails.orm.hibernate.cfg.Settings
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernateMappingBuilder
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

/**
 * With Hibernate 7, a cascadeValidate that names no mode is refused when the mapping is read: through
 * MappingBuilder.define and PropertyConfig, which bind it with a DataBinder that would otherwise keep the refusal in its
 * result and leave the option unset, and in a mapping block or in the global default, where a Boolean failed at the
 * first validate() with "No enum constant" and a String was ignored.
 */
@Issue(['https://github.com/apache/grails-core/issues/17012', 'https://github.com/apache/grails-core/issues/17517'])
class CascadeValidateRefusedSpec extends Specification {

    private static String refusalOf(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.cause) {
            if (cause.message?.startsWith('cascadeValidate must be one of')) {
                return cause.message
            }
        }
        return null
    }

    @Unroll
    void "#form refuses a cascadeValidate of #given"() {
        when:
        read.call()

        then:
        IllegalArgumentException e = thrown()
        e.message == "cascadeValidate must be one of default, none, owned or dirty, but was '${named}'"

        where:
        form                                      | given                  | named       | read
        'MappingBuilder.define'                   | "'sometimes'"          | 'sometimes' | { -> MappingBuilder.define { parts cascadeValidate: 'sometimes' }.build() }
        'MappingBuilder.define'                   | 'a GString'            | 'sometimes' | { -> MappingBuilder.define { parts cascadeValidate: "${'some'}times" }.build() }
        'MappingBuilder.define'                   | 'true'                 | 'true'      | { -> MappingBuilder.define { parts cascadeValidate: true }.build() }
        'MappingBuilder.define onto a mapping'    | "'sometimes'"          | 'sometimes' | { -> MappingBuilder.define { parts cascadeValidate: 'sometimes' }.configure(new Mapping()) }
        'MappingBuilder.define'                   | "'' for every property" | ''         | { -> MappingBuilder.define { '*'(cascadeValidate: '') }.build() }
        'PropertyConfig.configureNew'             | "'sometimes'"          | 'sometimes' | { -> PropertyConfig.configureNew([cascadeValidate: 'sometimes']) }
        'PropertyConfig.configureExisting'        | 'false'                | 'false'     | { -> PropertyConfig.configureExisting(new PropertyConfig(), [cascadeValidate: false]) }
        'a mapping block'                         | 'true'                 | 'true'      | { -> new HibernateMappingBuilder(new Mapping(), 'Foo').evaluate { parts cascadeValidate: true } }
        'a mapping block'                         | 'false for every property' | 'false' | { -> new HibernateMappingBuilder(new Mapping(), 'Foo').evaluate { '*'(cascadeValidate: false) } }
        'MappingBuilder.define'                   | false                  | 'false'     | { -> MappingBuilder.define { parts cascadeValidate: false }.build() }
        'a mapping block'                         | "'sometimes'"          | 'sometimes' | { -> new HibernateMappingBuilder(new Mapping(), 'Foo').evaluate { parts cascadeValidate: 'sometimes' } }
        'a mapping block'                         | 'a GString'            | 'sometimes' | { -> new HibernateMappingBuilder(new Mapping(), 'Foo').evaluate { parts cascadeValidate: "${'some'}times" } }
        'a mapping block'                         | "''"                   | ''          | { -> new HibernateMappingBuilder(new Mapping(), 'Foo').evaluate { parts cascadeValidate: '' } }
        'a mapping block'                         | 'false'                | 'false'     | { -> new HibernateMappingBuilder(new Mapping(), 'Foo').evaluate { parts cascadeValidate: false } }
        'a mapping block'                         | "'sometimes' for every property" | 'sometimes' | { -> new HibernateMappingBuilder(new Mapping(), 'Foo').evaluate { '*'(cascadeValidate: 'sometimes') } }
        'a mapping block'                         | "'' for every property" | ''          | { -> new HibernateMappingBuilder(new Mapping(), 'Foo').evaluate { '*'(cascadeValidate: '') } }
        'a mapping block'                         | 'true for every property' | 'true'      | { -> new HibernateMappingBuilder(new Mapping(), 'Foo').evaluate { '*'(cascadeValidate: true) } }
    }

    @Unroll
    void "#form reads a cascadeValidate of #value"() {
        expect:
        read.call(value).cascadeValidate == value

        where:
        form                               | value   | read
        'MappingBuilder.define'            | 'none'  | { String v -> MappingBuilder.define { parts cascadeValidate: v }.build().getPropertyConfig('parts') }
        'MappingBuilder.define'            | 'DIRTY' | { String v -> MappingBuilder.define { parts cascadeValidate: v }.build().getPropertyConfig('parts') }
        'PropertyConfig.configureNew'      | 'owned' | { String v -> PropertyConfig.configureNew([cascadeValidate: v]) }
        'PropertyConfig.configureExisting' | 'none'  | { String v -> PropertyConfig.configureExisting(new PropertyConfig(), [cascadeValidate: v]) }
        'MappingBuilder.define'            | null    | { String v -> MappingBuilder.define { parts cascadeValidate: v }.build().getPropertyConfig('parts') }
    }

    void "a datastore whose mapping block sets cascadeValidate to true does not start"() {
        when:
        new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'dataSource.url'             : 'jdbc:h2:mem:cascadeValidateRefusedBlock;LOCK_TIMEOUT=10000'
        ), CvrBooleanOwner, CvrBooleanPart).close()

        then:
        Throwable e = thrown()
        refusalOf(e) == "cascadeValidate must be one of default, none, owned or dirty, but was 'true'"
    }

    void "a datastore whose default mapping sets cascadeValidate to true does not start"() {
        when:
        new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'dataSource.url'             : 'jdbc:h2:mem:cascadeValidateRefusedDefault;LOCK_TIMEOUT=10000',
                'grails.gorm.default.mapping': { '*'(cascadeValidate: true) }
        ), CvrPlainOwner, CvrPlainPart).close()

        then:
        Throwable e = thrown()
        refusalOf(e) == "cascadeValidate must be one of default, none, owned or dirty, but was 'true'"
    }

    void "a datastore without cascadeValidate starts and validates the parts of an owner"() {
        given:
        HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'dataSource.url'             : 'jdbc:h2:mem:cascadeValidateRefusedPlain;LOCK_TIMEOUT=10000'
        ), CvrPlainOwner, CvrPlainPart)

        when:
        boolean valid = CvrPlainOwner.withNewSession {
            new CvrPlainOwner(name: 'o').addToParts(new CvrPlainPart()).validate()
        }

        then:
        !valid

        cleanup:
        datastore?.close()
    }
}

@Entity
class CvrBooleanOwner {

    String name

    static hasMany = [parts: CvrBooleanPart]

    static mapping = {
        parts cascadeValidate: true
    }
}

@Entity
class CvrBooleanPart {

    String name

    static belongsTo = [owner: CvrBooleanOwner]
}

@Entity
class CvrPlainOwner {

    String name

    static hasMany = [parts: CvrPlainPart]
}

@Entity
class CvrPlainPart {

    String name

    static belongsTo = [owner: CvrPlainOwner]

    static constraints = {
        name nullable: false
    }
}
