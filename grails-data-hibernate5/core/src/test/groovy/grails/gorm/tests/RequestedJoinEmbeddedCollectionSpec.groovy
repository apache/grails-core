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
import spock.lang.Specification

import jakarta.persistence.Embeddable

/**
 * A collection of embedded values, declared with {@code hasMany} and {@code embedded}, is not mapped with Hibernate 5:
 * the datastore is not built. So no query, and no join type requested for such a collection, reaches it.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. No adaptation to Hibernate 5 was needed.
 */
class RequestedJoinEmbeddedCollectionSpec extends Specification {

    void 'an entity with a collection of embedded values is not mapped'() {
        when:
        new HibernateDatastore(RequestedJoinEmbeddedOrder).close()

        then:
        final Exception e = thrown()
        rootCause(e) instanceof ClassCastException // Hibernate 7: MappingException
        rootCause(e).message.contains('EmbeddedCollectionWithMapping cannot be cast')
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
