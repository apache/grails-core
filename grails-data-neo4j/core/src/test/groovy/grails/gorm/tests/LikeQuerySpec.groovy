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
import org.apache.grails.data.neo4j.core.Neo4jGormDatastoreSpec

/**
 * @author graemerocher
 */
class LikeQuerySpec extends Neo4jGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(Pet, IndexedPet)
    }

    void "Test for like query"() {
        given:
        new Pet(name: "foo").save(flush:true, failOnError:true)
        new Pet(name: "bar").save(flush:true, failOnError:true)
        new Pet(name: "baz").save(flush:true, failOnError:true)
        new Pet(name: "foobar").save(flush:true, failOnError:true)
        new Pet(name: "*").save(flush:true, failOnError:true)
        new Pet(name: "**").save(flush:true, failOnError:true)
        new Pet(name: "***").save(flush:true, failOnError:true)

        manager.session.transaction.commit()
        manager.session.clear()

        when:

        def results = Pet.findAllByNameLike(search)
        println "FOUND ${results*.name} (EXPECTED $expected) for search [$search]"
        then:
        results*.name.sort() == expected

        where:
        search  | expected
        'f'     | []
        'foo'   | ['foo']
        'f%'    | ['foo', 'foobar']
        'f%o'   | ['foo']
        '%foo'  | ['foo']
        'foo%'  | ['foo', 'foobar']
        '%foo%' | ['foo', 'foobar']
        'f.*'   | []
        '*'     | ['*']
        '**'    | ['**']
        '.*'    | []
        '%'     | ['*', '**', '***', 'bar', 'baz', 'foo', 'foobar']
        '%%'    | ['*', '**', '***', 'bar', 'baz', 'foo', 'foobar']
    }

    void "like #search on an indexed property sees what the current transaction created and changed"() {
        given: 'committed pets'
        new IndexedPet(name: 'Old').save(flush: true, failOnError: true)
        new IndexedPet(name: 'Oda').save(flush: true, failOnError: true)
        new IndexedPet(name: '').save(flush: true, failOnError: true)
        manager.session.transaction.commit()
        manager.session.clear()

        and: 'a pet created and a pet renamed in a transaction that is still open'
        manager.session.beginTransaction()
        new IndexedPet(name: 'Ada').save(flush: true, failOnError: true)
        IndexedPet renamed = IndexedPet.findByName('Old')
        renamed.name = 'Olda'
        renamed.save(flush: true, failOnError: true)

        expect:
        IndexedPet.findAllByNameLike(search)*.name.sort() == expected
        IndexedPet.findAllByNameLike(search, [sort: 'name'])*.name == expected
        IndexedPet.countByNameLike(search) == expected.size()

        and: 'a negated like finds the others'
        IndexedPet.withCriteria { not { like('name', search) } }*.name.sort() == ['', 'Ada', 'Oda', 'Olda'] - expected

        where:
        search | expected
        '%'    | ['', 'Ada', 'Oda', 'Olda']
        '%%'   | ['', 'Ada', 'Oda', 'Olda']
        '%da'  | ['Ada', 'Oda', 'Olda']
        '%ld'  | []
        '%d%'  | ['Ada', 'Oda', 'Olda']
        '%ld%' | ['Olda']
        'O%'   | ['Oda', 'Olda']
        'O%a'  | ['Oda', 'Olda']
    }

    void "Test for ilike query"() {
        given:
        new Pet(name: "Foo").save(flush:true, failOnError:true)
        new Pet(name: "Bar").save(flush:true, failOnError:true)
        new Pet(name: "Baz").save(flush:true, failOnError:true)
        new Pet(name: "Foobar").save(flush:true, failOnError:true)
        new Pet(name: "*").save(flush:true, failOnError:true)
        new Pet(name: "**").save(flush:true, failOnError:true)
        new Pet(name: "***").save(flush:true, failOnError:true)
        manager.session.transaction.commit()
        manager.session.clear()

        when:
        def results = Pet.findAllByNameIlike(search)

        then:
        results*.name.sort() == expected

        where:
        search  | expected
        'f'     | []
        'foo'   | ['Foo']
        'f%'    | ['Foo', 'Foobar']
        'f%o'   | ['Foo']
        '%foo'  | ['Foo']
        'foo%'  | ['Foo', 'Foobar']
        '%foo%' | ['Foo', 'Foobar']
        'f.*'   | []
        '*'     | ['*']
        '**'    | ['**']
        '.*'    | []
        '%'     | ['*', '**', '***', 'Bar', 'Baz', 'Foo', 'Foobar']
        '%%'    | ['*', '**', '***', 'Bar', 'Baz', 'Foo', 'Foobar']
    }


    void "Test for rlike query"() {
        given:
        new Pet(name: "foo").save(flush:true, failOnError:true)
        new Pet(name: "bar").save(flush:true, failOnError:true)
        new Pet(name: "baz").save(flush:true, failOnError:true)
        new Pet(name: "foobar").save(flush:true, failOnError:true)
        new Pet(name: "*").save(flush:true, failOnError:true)
        new Pet(name: "**").save(flush:true, failOnError:true)
        new Pet(name: "***").save(flush:true, failOnError:true)
        manager.session.clear()

        when:
        def results = Pet.findAllByNameRlike(search)

        then:
        results*.name.sort() == expected

        where:
        search  | expected
        'f'     | []
        'foo'   | ['foo']
        /f\w+/    | ['foo', 'foobar']
        'f.o'   | ['foo']
        '.*foo'  | ['foo']
        'foo.*'  | ['foo', 'foobar']
    }
}

@Entity
class IndexedPet {

    String name

    static mapping = {
        name(index: true)
    }
}
