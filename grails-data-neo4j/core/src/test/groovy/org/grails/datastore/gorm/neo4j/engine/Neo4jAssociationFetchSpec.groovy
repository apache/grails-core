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
package org.grails.datastore.gorm.neo4j.engine

import java.util.function.Function

import jakarta.persistence.FetchType

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.annotation.Entity
import grails.neo4j.Relationship
import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.gorm.neo4j.GraphPersistentEntity
import org.grails.datastore.gorm.neo4j.Neo4jMappingContext
import org.grails.datastore.gorm.neo4j.connections.Neo4jConnectionSourceSettings

class Neo4jAssociationFetchSpec extends Specification {

    @Shared
    Neo4jMappingContext mappingContext = new Neo4jMappingContext(new Neo4jConnectionSourceSettings(),
            FetchPlain, FetchAuthor, FetchLazyAuthor, FetchBook, FetchShelf, FetchSpecialShelf, FetchAddress, FetchPerson, FetchCeleb, FetchFilm, FetchCast, FetchTagged)

    private String cypher(Class type, Map<String, FetchType> fetch = [:]) {
        GraphPersistentEntity entity = (GraphPersistentEntity) mappingContext.getPersistentEntity(type.name)
        CypherBuilder builder = new CypherBuilder(entity.labelsAsString)
        new Neo4jAssociationFetch(entity, { String name -> fetch[name] ?: FetchType.LAZY } as Function<String, FetchType>).addTo(builder)
        builder.build()
    }

    void "an entity without associations keeps the default return statement"() {
        expect:
        cypher(FetchPlain) == 'MATCH (n:FetchPlain) RETURN n as data\n'
    }

    @Unroll
    void "a #fetch #kind association returns #returned"() {
        expect:
        cypher(type, [(property): fetch]).endsWith(ending)

        where:
        kind      | type      | property | fetch           | returned         || ending
        'to-one'  | FetchBook | 'author' | FetchType.LAZY  | 'its identifier' || 'WITH n, collect(DISTINCT ID(authorNode)) as authorIds RETURN n as data\n, authorIds'
        'to-one'  | FetchBook | 'author' | FetchType.EAGER | 'its node'       || 'WITH n, collect(DISTINCT authorNode) as authorNodes RETURN n as data\n, authorNodes'
        'to-many mapped eager and lazy' | FetchLazyAuthor | 'books' | FetchType.EAGER | 'the identifiers' || 'WITH n, collect(DISTINCT ID(booksNode)) as booksIds RETURN n as data\n, booksIds'
        'to-many' | FetchAuthor | 'books' | FetchType.EAGER | 'the nodes'      || 'WITH n, collect(DISTINCT booksNode) as booksNodes RETURN n as data\n, booksNodes'
    }

    void "a to-many association that is neither mapped lazy nor fetched eagerly adds no column: it is loaded when it is read"() {
        expect:
        cypher(FetchAuthor) == 'MATCH (n:FetchAuthor) RETURN n as data\n'
    }

    void "each association has its own optional match and carries the columns of the ones before it"() {
        when:
        String cypher = cypher(FetchSpecialShelf, [books: FetchType.EAGER])

        then:
        cypher.count('OPTIONAL MATCH') == 3
        cypher.contains('WITH n, collect(DISTINCT booksNode) as booksNodes')
        cypher.contains('WITH n, booksNodes, collect(DISTINCT ID(curatorNode)) as curatorIds')
        cypher.contains('WITH n, booksNodes, curatorIds, collect(DISTINCT ID(ownerNode)) as ownerIds')
        cypher.endsWith('RETURN n as data\n, booksNodes, curatorIds, ownerIds')
    }

    void "a query for an entity also returns the associations its child entities declare"() {
        expect:
        cypher(FetchShelf).endsWith('RETURN n as data\n, curatorIds, ownerIds')
        cypher(FetchSpecialShelf).endsWith('RETURN n as data\n, curatorIds, ownerIds')
    }

    void "the whole statement names each relationship after the position of its association"() {
        expect:
        cypher(FetchSpecialShelf, [books: FetchType.EAGER]) == 'MATCH (n:FetchSpecialShelf) \n' +
                'OPTIONAL MATCH(n)-[r0:BOOKS]->(booksNode:FetchBook) WITH n, collect(DISTINCT booksNode) as booksNodes \n' +
                'OPTIONAL MATCH(n)-[r1:CURATOR]->(curatorNode:FetchAuthor) WITH n, booksNodes, collect(DISTINCT ID(curatorNode)) as curatorIds \n' +
                'OPTIONAL MATCH(n)-[r2:OWNER]->(ownerNode:FetchAuthor) WITH n, booksNodes, curatorIds, collect(DISTINCT ID(ownerNode)) as ownerIds ' +
                'RETURN n as data\n, booksNodes, curatorIds, ownerIds'
    }

    void "an eager association to a relationship entity also returns the relationships"() {
        expect:
        cypher(FetchCeleb, [appearances: FetchType.EAGER]) == 'MATCH (n:FetchCeleb) \n' +
                'OPTIONAL MATCH(n)-[r0]->(appearancesNode:FetchFilm) WITH n, collect(DISTINCT appearancesNode) as appearancesNodes, collect(r0) as appearancesRels ' +
                'RETURN n as data\n, appearancesNodes, appearancesRels'
    }

    void "a collection of simple values adds no column, as it is stored on the node"() {
        expect:
        cypher(FetchTagged) == 'MATCH (n:FetchTagged) RETURN n as data\n'
    }

    void "an association the query gives no fetch type for is read as not eager"() {
        given:
        GraphPersistentEntity entity = (GraphPersistentEntity) mappingContext.getPersistentEntity(FetchBook.name)
        CypherBuilder builder = new CypherBuilder(entity.labelsAsString)

        when:
        new Neo4jAssociationFetch(entity, { String name -> null } as Function<String, FetchType>).addTo(builder)

        then:
        builder.build().endsWith('WITH n, collect(DISTINCT ID(authorNode)) as authorIds RETURN n as data\n, authorIds')
    }

    void "an embedded association adds no column, as its properties are stored on the node"() {
        expect:
        cypher(FetchPerson) == 'MATCH (n:FetchPerson) RETURN n as data\n'
    }
}

@Entity
class FetchPlain {
    String name
}

@Entity
class FetchAuthor {
    String name
    static hasMany = [books: FetchBook]
}

@Entity
class FetchLazyAuthor {
    String name
    static hasMany = [books: FetchBook]
    static mapping = {
        books fetch: 'eager', lazy: true
    }
}

@Entity
class FetchBook {
    String title
    FetchAuthor author
    static belongsTo = [author: FetchAuthor]
}

@Entity
class FetchShelf {
    String label
    FetchAuthor owner
    static hasMany = [books: FetchBook]
}

@Entity
class FetchSpecialShelf extends FetchShelf {
    FetchAuthor curator
}

class FetchAddress {
    String city
}

@Entity
class FetchPerson {
    String name
    FetchAddress address
    static embedded = ['address']
}

@Entity
class FetchCeleb {
    String name
    static hasMany = [appearances: FetchCast]
}

@Entity
class FetchFilm {
    String title
}

@Entity
class FetchCast implements Relationship<FetchCeleb, FetchFilm> {
    String role
}

@Entity
class FetchTagged {
    String name
    static hasMany = [tags: String]
}
