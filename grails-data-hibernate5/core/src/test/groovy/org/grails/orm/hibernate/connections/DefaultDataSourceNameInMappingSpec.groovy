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
package org.grails.orm.hibernate.connections

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

/**
 * A mapping can name the default data source as 'DEFAULT', as the guide describes.
 */
@Issue('https://github.com/apache/grails-core/issues/17816')
class DefaultDataSourceNameInMappingSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(
            DatastoreUtils.createPropertyResolver(
                    'dataSource.url': 'jdbc:h2:mem:namedDefault;LOCK_TIMEOUT=10000',
                    'dataSource.dbCreate': 'create-drop',
                    'dataSources.lookup.url': 'jdbc:h2:mem:namedLookup;LOCK_TIMEOUT=10000',
                    'dataSources.lookup.dbCreate': 'create-drop'
            ),
            DefaultLastItem, DefaultFirstItem, DefaultOnlyItem
    )

    void '#domainClass.simpleName is mapped to the default data source and to lookup'() {
        when: 'saving in the default data source'
        domainClass.withNewTransaction {
            domainClass.newInstance(name: 'one').save(flush: true, failOnError: true)
        }

        and: 'saving in the lookup data source'
        domainClass.lookup.withNewTransaction {
            domainClass.newInstance(name: 'two').lookup.save(flush: true, failOnError: true)
        }

        then: 'each data source has its own instance'
        domainClass.withNewTransaction { domainClass.list()*.name } == ['one']
        domainClass.lookup.withNewTransaction { domainClass.lookup.list()*.name } == ['two']

        where:
        domainClass << [DefaultLastItem, DefaultFirstItem]
    }

    void 'a domain class mapped with datasource DEFAULT uses the default data source'() {
        when:
        DefaultOnlyItem.withNewTransaction {
            new DefaultOnlyItem(name: 'one').save(flush: true, failOnError: true)
        }

        then:
        DefaultOnlyItem.withNewTransaction { DefaultOnlyItem.list()*.name } == ['one']
    }
}

@Entity
class DefaultLastItem {

    String name

    static mapping = {
        datasources(['lookup', 'DEFAULT'])
    }
}

@Entity
class DefaultFirstItem {

    String name

    static mapping = {
        datasources(['DEFAULT', 'lookup'])
    }
}

@Entity
class DefaultOnlyItem {

    String name

    static mapping = {
        datasource('DEFAULT')
    }
}
