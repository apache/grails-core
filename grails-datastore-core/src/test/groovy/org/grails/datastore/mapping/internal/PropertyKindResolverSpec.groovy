/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.grails.datastore.mapping.internal

import grails.gorm.annotation.Entity
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.ToOne

/**
 * What a property name in a criterion means: one row for each kind, written against the entity shape of the criteria
 * grid (a plain value, a nullable value, the identifier, an association, an embedded value, a collection of basic values and
 * a collection of entities), and the names that are paths through them.
 */
class PropertyKindResolverSpec extends Specification {

    @Shared
    PersistentEntity member

    void setupSpec() {
        KeyValueMappingContext context = new KeyValueMappingContext('test')
        context.addPersistentEntities(ResolverMember, ResolverTeam, ResolverAddress)
        member = context.getPersistentEntity(ResolverMember.name)
    }

    @Unroll
    void 'the name #name means #kind'() {
        when:
        PropertyResolution resolution = PropertyKindResolver.resolve(member, name)

        then:
        resolution.kind == kind
        resolution.name == resolvedName
        resolution.rest == rest
        (resolution.target?.javaClass) == target

        where:
        name              | kind                               | resolvedName | rest   | target
        'name'            | PropertyKind.PLAIN                 | 'name'       | null   | null
        'age'             | PropertyKind.PLAIN                 | 'age'        | null   | null
        'id'              | PropertyKind.IDENTITY              | 'id'         | null   | null
        'team'            | PropertyKind.TO_ONE                | 'team'       | null   | ResolverTeam
        'tags'            | PropertyKind.BASIC_COLLECTION      | 'tags'       | null   | null
        'colleagues'      | PropertyKind.TO_MANY               | 'colleagues' | null   | ResolverMember
        'address'         | PropertyKind.EMBEDDED              | 'address'    | null   | ResolverAddress
        'team.id'         | PropertyKind.ASSOCIATION_ID        | 'team'       | 'id'   | ResolverTeam
        'team.name'       | PropertyKind.ASSOCIATION_PATH      | 'team'       | 'name' | ResolverTeam
        'team.lead.name'  | PropertyKind.ASSOCIATION_PATH      | 'team'       | 'lead.name' | ResolverTeam
        'colleagues.name' | PropertyKind.ASSOCIATION_PATH      | 'colleagues' | 'name' | ResolverMember
        'address.city'    | PropertyKind.EMBEDDED_PATH         | 'address'    | 'city' | ResolverAddress
        'tags.foo'        | PropertyKind.UNKNOWN               | 'tags.foo'   | null   | null
        'team.nosuch'     | PropertyKind.ASSOCIATION_PATH      | 'team'       | 'nosuch' | ResolverTeam
        'nothing'         | PropertyKind.UNKNOWN               | 'nothing'    | null   | null
        'nothing.name'    | PropertyKind.UNKNOWN               | 'nothing.name' | null | null
        'name.length'     | PropertyKind.UNKNOWN               | 'name.length' | null  | null
        'team.'           | PropertyKind.UNKNOWN               | 'team.'      | null   | null
        '.name'           | PropertyKind.UNKNOWN               | '.name'      | null   | null
        ''                | PropertyKind.UNKNOWN               | ''           | null   | null
    }

    void 'a part of a composite identifier is an identifier, and so is its name through an association'() {
        given: 'entities that report a composite identifier, which a datastore with its own mapping layer does'
        PersistentProperty first = Stub(PersistentProperty) { getName() >> 'first' }
        PersistentProperty last = Stub(PersistentProperty) { getName() >> 'last' }
        PersistentProperty label = Stub(PersistentProperty) { getName() >> 'label' }
        PersistentEntity composite = Stub(PersistentEntity) {
            getCompositeIdentity() >> ([first, last] as PersistentProperty[])
            isIdentityName(_) >> { String name -> name == 'id' }
            getPropertyByName('first') >> first
            getPropertyByName('last') >> last
            getPropertyByName('label') >> label
            getPropertyByName('id') >> null
        }
        ToOne owner = Stub(ToOne) {
            getName() >> 'owner'
            getAssociatedEntity() >> composite
        }
        PersistentEntity holder = Stub(PersistentEntity) {
            isIdentityName(_) >> { String name -> name == 'id' }
            getPropertyByName('owner') >> owner
        }

        expect:
        PropertyKindResolver.resolve(composite, 'first').kind == PropertyKind.IDENTITY
        PropertyKindResolver.resolve(composite, 'first').property.name == 'first'
        PropertyKindResolver.resolve(composite, 'last').kind == PropertyKind.IDENTITY
        PropertyKindResolver.resolve(composite, 'id').kind == PropertyKind.IDENTITY
        PropertyKindResolver.resolve(composite, 'id').property == null
        PropertyKindResolver.resolve(composite, 'label').kind == PropertyKind.PLAIN
        PropertyKindResolver.resolve(holder, 'owner.first').kind == PropertyKind.ASSOCIATION_ID
        PropertyKindResolver.resolve(holder, 'owner.id').kind == PropertyKind.ASSOCIATION_ID
        PropertyKindResolver.resolve(holder, 'owner.label').kind == PropertyKind.ASSOCIATION_PATH
    }

    void 'a missing entity or name is unknown, and does not throw'() {
        expect:
        PropertyKindResolver.resolve(null, 'name').kind == PropertyKind.UNKNOWN
        PropertyKindResolver.resolve(member, null).kind == PropertyKind.UNKNOWN
    }

    void 'the property of a resolved name is the entity property, and the one of a path is the first segment'() {
        expect:
        PropertyKindResolver.resolve(member, 'name').property.name == 'name'
        PropertyKindResolver.resolve(member, 'team.name').property.name == 'team'
        PropertyKindResolver.resolve(member, 'address.city').property.name == 'address'
        PropertyKindResolver.resolve(member, 'nothing').property == null
    }

    void 'the rest of a path resolves against the target entity'() {
        given:
        PropertyResolution through = PropertyKindResolver.resolve(member, 'team.lead.name')

        when:
        PropertyResolution rest = PropertyKindResolver.resolve(through.target, through.rest)

        then:
        rest.kind == PropertyKind.ASSOCIATION_PATH
        rest.name == 'lead'
        rest.rest == 'name'
        rest.target.javaClass == ResolverMember
    }
}

@Entity
class ResolverMember {

    Long id
    String name
    Integer age
    ResolverTeam team
    ResolverAddress address
    List<String> tags

    static hasMany = [tags: String, colleagues: ResolverMember]
    static embedded = ['address']
}

@Entity
class ResolverTeam {

    Long id
    String name
    ResolverMember lead
}

class ResolverAddress {

    String city
}
