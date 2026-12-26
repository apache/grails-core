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
package org.grails.orm.hibernate

import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.tests.HibernateGormDatastoreSpec
import org.hibernate.Length
import org.hibernate.collection.spi.PersistentCollection
import org.hibernate.collection.spi.PersistentMap
import org.hibernate.collection.spi.PersistentSet
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.mapping.Collection
import org.hibernate.mapping.Column
import org.hibernate.metamodel.CollectionClassification
import org.hibernate.persister.collection.CollectionPersister
import org.hibernate.usertype.UserCollectionType
import spock.lang.Issue
import spock.lang.Unroll

/**
 * The column of the values of a map is the column of a value: a type or a column configuration that the mapping gives
 * the property applies to it, as it does for the elements of a list. {@code maxSize} of a collection bounds the
 * number of its elements, and {@code inList} lists whole collections, so neither gives the column of its elements a
 * length.
 */
@Issue('https://github.com/apache/grails-core/issues/16897')
class MapElementColumnSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(MapEltPlain, MapEltText, MapEltMaxSize, MapEltJoinColumn, MapEltUserTypeMapping, SetEltUserTypeMapping,
                ListEltText, ListEltMaxSize, ListEltInList)
    }

    private Column elementColumn(Class<?> type, String property) {
        Collection collection = datastore.getMetadata().getCollectionBinding(type.name + '.' + property)
        collection.element.columns.first() as Column
    }

    private Column indexColumn(Class<?> type, String property) {
        ((org.hibernate.mapping.IndexedCollection) datastore.getMetadata().getCollectionBinding(type.name + '.' + property))
                .index.columns.first() as Column
    }

    void "a map of strings keeps the default length without a mapping"() {
        expect:
        elementColumn(MapEltPlain, 'body').length == null
    }

    @Unroll
    void "#label gives the element column of a map the length it gives the elements of a list"() {
        expect:
        elementColumn(mapType, 'body').length == elementColumn(listType, 'body').length
        elementColumn(mapType, 'body').length == expected

        where:
        label                | mapType        | listType      | expected
        "type: 'text'"       | MapEltText     | ListEltText   | Length.LONG32 as Long
        'maxSize'            | MapEltMaxSize  | ListEltMaxSize | null
    }

    void "a list that is within maxSize is saved, whatever the length of its element"() {
        when: 'one element of six characters, with maxSize 2: the number of elements is within it'
        ListEltMaxSize saved = new ListEltMaxSize(body: ['abcdef']).save(flush: true, failOnError: true)

        then:
        saved.id != null
    }

    void "an inList whose allowed values are lists leaves the length of the element column"() {
        expect:
        elementColumn(ListEltInList, 'body').length == null
    }

    void "a list of text keeps its order and stores a value longer than 255 characters"() {
        given:
        String long300 = 'x' * 300
        ListEltText saved = new ListEltText(body: ['b', long300, 'a']).save(flush: true, failOnError: true)
        ListEltText.withSession { it.clear() }

        expect:
        ListEltText.get(saved.id).body as List<String> == ['b', long300, 'a']
    }

    void "maxSize of a list bounds the number of its elements, not their length"() {
        given:
        ListEltMaxSize tooMany = new ListEltMaxSize(body: ['a', 'b', 'c'])

        expect:
        new ListEltMaxSize(body: ['abcdef', 'ghijkl']).validate()
        !tooMany.validate()
        tooMany.errors.getFieldError('body') != null
    }

    void "inList lists whole lists, and a list is valid when it is one of them"() {
        expect:
        new ListEltInList(body: ['a']).validate()
        new ListEltInList(body: ['b']).validate()
        !new ListEltInList(body: ['c']).validate()
        !new ListEltInList(body: ['a', 'b']).validate()
    }

    private static final String DYNAMIC_SET_TYPE = 'org.grails.orm.hibernate.DynSetCollectionType'

    /** a class that only the loader that defines it can see, as a type of another module is */
    private static ClassLoader dynamicTypeLoader() {
        GroovyClassLoader loader = new GroovyClassLoader(MapElementColumnSpec.classLoader)
        loader.parseClass("package org.grails.orm.hibernate\nclass DynSetCollectionType extends SetEltUserType { }\n")
        loader
    }

    @Unroll
    void "a user collection type registered on the owner is #outcome when its class is #where"() {
        given: 'the loader the datastore is given reaches the bootstrap context of Hibernate, and the loader of the thread is the application loader'
        HibernateDatastore other = new HibernateDatastore(configLoader == 'dynamic' ? ['hibernate.classLoaders': dynamicTypeLoader()] : [:], DynSetTypeOwner)

        expect: 'the type is the collection type when Hibernate can load its class from the bootstrap context, whatever the loader of the thread sees'
        other.metadata.getCollectionBinding(DynSetTypeOwner.name + '.tags').typeName == expectedTypeName

        cleanup:
        other?.close()

        where:
        configLoader | where                                                         | outcome                      | expectedTypeName
        'app'        | 'visible to no loader that Hibernate uses'                    | 'read as the element type'   | null
        'dynamic'    | 'visible to the bootstrap context and not to the thread'      | 'kept as the collection type' | DYNAMIC_SET_TYPE
    }

    void "a user collection type registered with a user-type mapping is the collection type of a map and a set, and text still applies to the elements only"() {
        expect: 'the type registered for the class of the property is the collection type, not the text type of the elements'
        datastore.getMetadata().getCollectionBinding(MapEltUserTypeMapping.name + '.body').typeName == MapEltUserType.name
        datastore.getMetadata().getCollectionBinding(SetEltUserTypeMapping.name + '.tags').typeName == SetEltUserType.name
        datastore.getMetadata().getCollectionBinding(MapEltText.name + '.body').typeName == null
    }

    void "a join table column configuration names the element column of a map"() {
        expect:
        elementColumn(MapEltJoinColumn, 'body').name == 'body_value'
        elementColumn(MapEltJoinColumn, 'body').length == null
    }

    void "the key column of a map is not changed by the mapping of its values"() {
        expect:
        indexColumn(MapEltText, 'body').length == null
        indexColumn(MapEltMaxSize, 'body').length == null
    }
}

@Entity
class MapEltPlain implements HibernateEntity<MapEltPlain> {
    Map<String, String> body
}

@Entity
class MapEltText implements HibernateEntity<MapEltText> {
    Map<String, String> body

    static mapping = {
        body type: 'text'
    }
}

@Entity
class MapEltMaxSize implements HibernateEntity<MapEltMaxSize> {
    Map<String, String> body

    static constraints = {
        body maxSize: 2
    }
}

@Entity
class MapEltJoinColumn implements HibernateEntity<MapEltJoinColumn> {
    Map<String, String> body

    static mapping = {
        body joinTable: [column: 'body_value']
    }
}

@Entity
class ListEltText implements HibernateEntity<ListEltText> {
    List<String> body
    static hasMany = [body: String]

    static mapping = {
        body type: 'text'
    }
}

@Entity
class ListEltMaxSize implements HibernateEntity<ListEltMaxSize> {
    List<String> body
    static hasMany = [body: String]

    static constraints = {
        body maxSize: 2
    }
}

@Entity
class ListEltInList implements HibernateEntity<ListEltInList> {
    List<String> body
    static hasMany = [body: String]

    static constraints = {
        body inList: [['a'], ['b']]
    }
}

@Entity
class MapEltUserTypeMapping implements HibernateEntity<MapEltUserTypeMapping> {
    Map<String, String> body

    static mapping = {
        'user-type'(type: MapEltUserType, class: Map)
    }
}

@Entity
class SetEltUserTypeMapping implements HibernateEntity<SetEltUserTypeMapping> {
    Set<String> tags
    static hasMany = [tags: String]

    static mapping = {
        'user-type'(type: SetEltUserType, class: Set)
    }
}

@Entity
class DynSetTypeOwner implements HibernateEntity<DynSetTypeOwner> {
    Set<String> tags
    static hasMany = [tags: String]

    static mapping = {
        'user-type'(type: 'org.grails.orm.hibernate.DynSetCollectionType', class: Set)
    }
}

class MapEltUserType implements UserCollectionType {

    CollectionClassification getClassification() {
        CollectionClassification.MAP
    }

    Class<?> getCollectionClass() {
        Map
    }

    PersistentCollection<?> instantiate(SharedSessionContractImplementor session, CollectionPersister persister) {
        new PersistentMap(session)
    }

    PersistentCollection<?> wrap(SharedSessionContractImplementor session, Object collection) {
        new PersistentMap(session, (Map) collection)
    }

    Iterator<?> getElementsIterator(Object collection) {
        ((Map) collection).values().iterator()
    }

    boolean contains(Object collection, Object entity) {
        ((Map) collection).containsValue(entity)
    }

    Object indexOf(Object collection, Object entity) {
        ((Map) collection).find { it.value == entity }?.key
    }

    Object replaceElements(Object original, Object target, CollectionPersister persister, Object owner, Map copyCache,
                           SharedSessionContractImplementor session) {
        ((Map) target).clear()
        ((Map) target).putAll((Map) original)
        target
    }

    Object instantiate(int anticipatedSize) {
        anticipatedSize < 0 ? new HashMap() : new HashMap(anticipatedSize)
    }
}

class SetEltUserType implements UserCollectionType {

    CollectionClassification getClassification() {
        CollectionClassification.SET
    }

    Class<?> getCollectionClass() {
        Set
    }

    PersistentCollection<?> instantiate(SharedSessionContractImplementor session, CollectionPersister persister) {
        new PersistentSet(session)
    }

    PersistentCollection<?> wrap(SharedSessionContractImplementor session, Object collection) {
        new PersistentSet(session, (Set) collection)
    }

    Iterator<?> getElementsIterator(Object collection) {
        ((Set) collection).iterator()
    }

    boolean contains(Object collection, Object entity) {
        ((Set) collection).contains(entity)
    }

    Object indexOf(Object collection, Object entity) {
        null
    }

    Object replaceElements(Object original, Object target, CollectionPersister persister, Object owner, Map copyCache,
                           SharedSessionContractImplementor session) {
        ((Set) target).clear()
        ((Set) target).addAll((Set) original)
        target
    }

    Object instantiate(int anticipatedSize) {
        anticipatedSize < 0 ? new HashSet() : new HashSet(anticipatedSize)
    }
}
