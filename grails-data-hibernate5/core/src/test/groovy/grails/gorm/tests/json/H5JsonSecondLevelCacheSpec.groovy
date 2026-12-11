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

import org.hibernate.stat.CacheRegionStatistics
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore

/**
 * The second-level cache keeps a JSON value as its document, so each session that reads an entity from the cache
 * gets a value of its own.
 */
@Issue('https://github.com/apache/grails-core/issues/14594')
class H5JsonSecondLevelCacheSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore

    void setupSpec() {
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'dataSource.url'        : 'jdbc:h2:mem:h5JsonSecondLevelCacheSpec;LOCK_TIMEOUT=10000',
                'dataSource.dbCreate'   : 'create-drop',
                'hibernate.hbm2ddl.auto': 'create',
                'hibernate.cache'       : ['use_second_level_cache': true, 'region.factory_class': 'org.hibernate.cache.ehcache.EhCacheRegionFactory'],
        ]), H5JsonCached)
        datastore.sessionFactory.statistics.statisticsEnabled = true
    }

    void "a JSON value read from the second-level cache is a value of its own, and a change in place updates the cache"() {
        given:
        Long id = H5JsonCached.withNewTransaction {
            new H5JsonCached(attributes: [color: 'red', sizes: [1, 2]], line: new H5JsonCachedLine(sku: 'A')).save(flush: true, failOnError: true).id
        }
        datastore.sessionFactory.cache.evictAllRegions()

        when: 'two sessions read the entity, the second from the cache'
        H5JsonCached first = H5JsonCached.withNewTransaction { H5JsonCached.get(id) }
        long hitsBefore = cacheStatistics().hitCount
        H5JsonCached second = H5JsonCached.withNewTransaction { H5JsonCached.get(id) }

        then:
        cacheStatistics().hitCount == hitsBefore + 1
        second.attributes == [color: 'red', sizes: [1, 2]]
        second.line instanceof H5JsonCachedLine && second.line.sku == 'A'
        !second.attributes.is(first.attributes)
        !second.line.is(first.line)

        when: 'one of them is changed in place'
        first.attributes.sizes << 3

        then: 'the other is not'
        second.attributes.sizes == [1, 2]

        when: 'an entity read from the cache is changed in place and flushed'
        H5JsonCached.withNewTransaction {
            H5JsonCached cached = H5JsonCached.get(id)
            cached.attributes.color = 'blue'
            cached.line.sku = 'B'
        }
        H5JsonCached reread = H5JsonCached.withNewTransaction { H5JsonCached.get(id) }

        then:
        reread.attributes == [color: 'blue', sizes: [1, 2]]
        reread.line.sku == 'B'
        reread.version == 1
    }

    private CacheRegionStatistics cacheStatistics() {
        datastore.sessionFactory.statistics.getCacheRegionStatistics(datastore.sessionFactory.statistics.secondLevelCacheRegionNames[0])
    }
}

@Entity
class H5JsonCached {

    Map<String, Object> attributes
    H5JsonCachedLine line

    static mapping = {
        cache true
        attributes type: 'json'
        line type: 'json'
    }
}

class H5JsonCachedLine {
    String sku
}
