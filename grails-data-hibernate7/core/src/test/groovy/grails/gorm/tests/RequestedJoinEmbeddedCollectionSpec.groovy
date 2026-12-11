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
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.MappingException
import spock.lang.Specification

import jakarta.persistence.Embeddable

/**
 * A collection of embedded values, declared with {@code hasMany} and {@code embedded}, is not mapped with Hibernate 7:
 * the session factory is not built. So no query, and no join type requested for such a collection, reaches it. When
 * this mapping is supported, a join type requested for the collection needs tests of its own, for a list, a count, an
 * update and a delete.
 */
class RequestedJoinEmbeddedCollectionSpec extends Specification {

    void 'an entity with a collection of embedded values is not mapped'() {
        when:
        new HibernateDatastore(RequestedJoinEmbeddedOrder).close()

        then:
        final Exception e = thrown()
        rootCause(e) instanceof MappingException
    }

    private static Throwable rootCause(Throwable e) {
        Throwable root = e
        while (root.cause != null && !root.cause.is(root)) {
            root = root.cause
        }
        root
    }
}

@Embeddable
class RequestedJoinEmbeddedLineItem {
    String sku
}

@Entity
class RequestedJoinEmbeddedOrder {
    String name
    static hasMany = [items: RequestedJoinEmbeddedLineItem]
    static embedded = ['items']
}
