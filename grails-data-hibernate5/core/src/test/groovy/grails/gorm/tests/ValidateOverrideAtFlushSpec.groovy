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

import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.dialect.H2Dialect

/**
 * A flush validates through the instance, on the default connection and on a named one, so an override of {@code validate(Map)}
 * runs at the flush and can refuse the update, in an application that maps entities to a second data source too.
 */
@Issue('https://github.com/apache/grails-core/issues/16934')
class ValidateOverrideAtFlushSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
            'dataSource.url'      : 'jdbc:h2:mem:voafDefault;LOCK_TIMEOUT=10000',
            'dataSource.dbCreate' : 'create-drop',
            'dataSource.dialect'  : H2Dialect.name,
            'dataSources.second'  : [url: 'jdbc:h2:mem:voafSecond;LOCK_TIMEOUT=10000']
    ]), VoafOverride, VoafPlain)

    void setup() {
        VoafOverride.withNewTransaction { VoafOverride.executeUpdate('delete from VoafOverride') }
        VoafPlain.withNewTransaction { VoafPlain.executeUpdate('delete from VoafPlain') }
        VoafOverride.second.withNewTransaction { VoafOverride.second.executeUpdate('delete from VoafOverride') }
    }

    @Unroll
    void 'a managed update to #value, #path, runs the override of validate(Map) at the flush and keeps #stored'() {
        given:
        Long id = VoafOverride.withNewTransaction { new VoafOverride(code: 'original').save(flush: true).id }
        VoafOverride.calls.clear()

        when:
        VoafOverride.withNewTransaction {
            VoafOverride book = VoafOverride.get(id)
            book.code = value
            if (explicitSave) {
                book.save()
            }
        }

        then: 'the stored value is read through a fresh session after the commit'
        VoafOverride.withNewSession { VoafOverride.list()*.code } == [stored]
        VoafOverride.calls == calls

        where:
        path                  | explicitSave | value      || stored     | calls
        'alone'               | false        | 'refused'  || 'original' | ['refused']
        'alone'               | false        | 'allowed'  || 'allowed'  | ['allowed']
        'alone'               | false        | 'original' || 'original' | []
        'with an explicit save' | true       | 'refused'  || 'original' | ['refused']
        'with an explicit save' | true       | 'allowed'  || 'allowed'  | ['allowed']
        'with an explicit save' | true       | 'original' || 'original' | []
    }

    @Unroll
    void 'a managed update to #value on the second connection, #path, runs the override of validate(Map) at the flush and keeps #stored'() {
        given:
        Long id = VoafOverride.second.withNewTransaction { new VoafOverride(code: 'original').second.save(validate: false, flush: true).id }
        VoafOverride.calls.clear()

        when:
        VoafOverride.second.withNewTransaction {
            VoafOverride book = VoafOverride.second.get(id)
            book.code = value
            if (explicitSave) {
                book.second.save()
            }
        }

        then: 'the stored value is read through a fresh session after the commit'
        VoafOverride.withNewSession { VoafOverride.second.withNewSession { VoafOverride.second.list()*.code } } == [stored]
        VoafOverride.calls == calls

        where:
        path                    | explicitSave | value      || stored     | calls
        'alone'                 | false        | 'refused'  || 'original' | ['refused']
        'alone'                 | false        | 'allowed'  || 'allowed'  | ['allowed']
        'alone'                 | false        | 'original' || 'original' | []
        'with an explicit save' | true         | 'refused'  || 'original' | ['refused']
        'with an explicit save' | true         | 'allowed'  || 'allowed'  | ['allowed']
        'with an explicit save' | true         | 'original' || 'original' | []
    }

    void 'the unique constraint of the default connection still refuses a duplicate at a flush'() {
        given:
        VoafPlain.withNewTransaction {
            new VoafPlain(code: 'original').save(flush: true)
            new VoafPlain(code: 'other').save(flush: true)
        }

        when:
        VoafPlain.withNewTransaction {
            VoafPlain other = VoafPlain.findByCode('other')
            other.code = 'original'
            other.save()
        }

        then:
        VoafPlain.withNewSession { VoafPlain.list()*.code.sort() } == ['original', 'other']
    }
}

@Entity
class VoafOverride {
    String code
    static final List<String> calls = Collections.synchronizedList([])

    static constraints = {
        code unique: true
    }

    static mapping = {
        datasource 'ALL'
    }

    boolean validate(Map args) {
        calls << code
        return code != 'refused'
    }
}

@Entity
class VoafPlain {
    String code

    static constraints = {
        code unique: true
    }

    static mapping = {
        datasource 'ALL'
    }
}
