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
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * The restrictions of a block over a collection of basic values are tests of one element, and the database compares the
 * values, so on a database whose collation takes {@code 'alpha'} and {@code 'ALPHA'} for equal, an element that is one of
 * them satisfies both restrictions. The restrictions are not narrowed to the values they share as Java strings.
 */
class ElementCollectionCollationSpec extends Specification {


    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
            (Settings.SETTING_DB_CREATE): 'create-drop',
            'dataSource.url': 'jdbc:h2:mem:elementCollectionCollation;COLLATION=ENGLISH STRENGTH PRIMARY;DB_CLOSE_DELAY=-1'), EcTagged, EcShelf)

    void setup() {
        EcTagged.withNewTransaction {
            EcShelf.executeUpdate('delete from EcShelf')
            EcTagged.executeUpdate('delete from EcTagged')
            new EcTagged(name: 'o1', tags: ['alpha', 'beta']).save(failOnError: true)
            new EcTagged(name: 'o2', tags: ['ALPHA']).save(failOnError: true)
            EcTagged o3 = new EcTagged(name: 'o3', tags: ['gamma']).save(failOnError: true)
            EcTagged o4 = new EcTagged(name: 'o4', tags: ['beta']).save(failOnError: true)
            new EcShelf(label: 's1', item: EcTagged.findByName('o1')).save(failOnError: true)
            new EcShelf(label: 's2', item: EcTagged.findByName('o2')).save(failOnError: true)
            new EcShelf(label: 's3', item: o3).save(failOnError: true, flush: true)
        }
    }

    private static final Map<String, List<Map>> BLOCKS = [
        'eq alpha, eq ALPHA'               : [[op: 'eq', values: ['alpha']], [op: 'eq', values: ['ALPHA']]],
        'eq ALPHA, eq alpha'               : [[op: 'eq', values: ['ALPHA']], [op: 'eq', values: ['alpha']]],
        'eq alpha, eq beta'                : [[op: 'eq', values: ['alpha']], [op: 'eq', values: ['beta']]],
        'in alpha and beta, eq ALPHA'      : [[op: 'in', values: ['alpha', 'beta']], [op: 'eq', values: ['ALPHA']]],
        'in beta and gamma, eq ALPHA'      : [[op: 'in', values: ['beta', 'gamma']], [op: 'eq', values: ['ALPHA']]],
        'in alpha and gamma, in ALPHA and Beta' : [[op: 'in', values: ['alpha', 'gamma']], [op: 'in', values: ['ALPHA', 'Beta']]],
        'eq beta, eq BETA'                 : [[op: 'eq', values: ['beta']], [op: 'eq', values: ['BETA']]],
        'eq alpha, eq ALPHA, in Alpha'     : [[op: 'eq', values: ['alpha']], [op: 'eq', values: ['ALPHA']], [op: 'in', values: ['Alpha']]],
        'eq alpha, eq ALPHA, eq beta'      : [[op: 'eq', values: ['alpha']], [op: 'eq', values: ['ALPHA']], [op: 'eq', values: ['beta']]],
        'eq gamma, in an empty list'       : [[op: 'eq', values: ['gamma']], [op: 'in', values: []]],
        'eq alpha, eq alpha'               : [[op: 'eq', values: ['alpha']], [op: 'eq', values: ['alpha']]],
    ]

    // the owners that have one element which satisfies every restriction, for the collation that takes alpha and ALPHA for equal
    private static final Map<String, List<String>> OWNERS = [
        'eq alpha, eq ALPHA'               : ['o1', 'o2'],
        'eq ALPHA, eq alpha'               : ['o1', 'o2'],
        'eq alpha, eq beta'                : [],
        'in alpha and beta, eq ALPHA'      : ['o1', 'o2'],
        'in beta and gamma, eq ALPHA'      : [],
        'in alpha and gamma, in ALPHA and Beta' : ['o1', 'o2'],
        'eq beta, eq BETA'                 : ['o1', 'o4'],
        'eq alpha, eq ALPHA, in Alpha'     : ['o1', 'o2'],
        'eq alpha, eq ALPHA, eq beta'      : [],
        'eq gamma, in an empty list'       : [],
        'eq alpha, eq alpha'               : ['o1', 'o2'],
    ]

    void "a block with #block over a collection of strings matches #expected, as the database compares the values, #how"() {
        given:
        List<Map> restrictions = BLOCKS[block]
        Closure inBlock = {
            restrictions.each { Map r ->
                if (r.op == 'eq') {
                    eq('elements', r.values[0])
                } else {
                    'in'('elements', r.values)
                }
            }
        }

        expect:
        EcTagged.withNewSession {
            EcTagged.createCriteria().list { tags(inBlock) }*.name.sort() == expected
        }

        where:
        block << BLOCKS.keySet().toList()
        expected = OWNERS[block]
        how = 'on a case-insensitive collation'
    }

    private static final Closure SAME_ELEMENT = { eq('elements', 'alpha'); eq('elements', 'ALPHA') }

    void "a block of two restrictions finds the element the database takes for equal #position"() {
        expect:
        EcTagged.withNewSession {
            find.call(SAME_ELEMENT)
        } == expected

        where:
        position                           | find                                                                                     || expected
        'directly'                         | { Closure b -> EcTagged.createCriteria().list { tags(b) }*.name.sort() }                  || ['o1', 'o2']
        'in an or beside another test'     | { Closure b -> EcTagged.createCriteria().list { or { tags(b); eq('name', 'o3') } }*.name.sort() } || ['o1', 'o2', 'o3']
        'in an and with another test'      | { Closure b -> EcTagged.createCriteria().list { and { tags(b); eq('name', 'o2') } }*.name.sort() } || ['o2']
        'under a not'                      | { Closure b -> EcTagged.createCriteria().list { not { tags(b) } }*.name.sort() }          || ['o1', 'o3', 'o4']
        'in an association block'          | { Closure b -> EcShelf.createCriteria().list { item { tags(b) } }*.label.sort() }         || ['s1', 's2']
        'in an or in an association block' | { Closure b -> EcShelf.createCriteria().list { item { or { tags(b); eq('name', 'o3') } } }*.label.sort() } || ['s1', 's2', 's3']
    }
}

@Entity
class EcShelf {
    String label
    EcTagged item
}

@Entity
class EcTagged {
    String name
    static hasMany = [tags: String]
}
