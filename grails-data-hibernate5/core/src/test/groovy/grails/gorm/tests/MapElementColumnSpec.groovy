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
import org.grails.orm.hibernate.cfg.HibernateMappingContextConfiguration
import org.hibernate.boot.model.TypeContributions
import org.hibernate.boot.model.TypeContributor
import org.hibernate.service.ServiceRegistry
import org.hibernate.collection.internal.PersistentList
import org.hibernate.internal.util.ReflectHelper
import org.hibernate.collection.internal.PersistentMap
import org.hibernate.collection.internal.PersistentSet
import org.hibernate.collection.spi.PersistentCollection
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.mapping.Collection
import org.hibernate.mapping.Column
import org.hibernate.mapping.IndexedCollection
import org.hibernate.persister.collection.CollectionPersister
import org.hibernate.type.StringType
import org.hibernate.usertype.UserCollectionType
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The element column of a basic collection takes the type that the mapping gives the property: {@code type: 'text'}
 * maps the elements of a map and of a list as text. {@code maxSize} of a collection bounds the number of its
 * elements, and {@code inList} lists whole collections, so neither gives the column of its elements a length.
 */
@Issue('https://github.com/apache/grails-core/issues/16897')
class MapElementColumnSpec extends Specification {

    @Shared @AutoCleanup HibernateDatastore datastore = new HibernateDatastore(
            MapEltPlain, MapEltText, MapEltMaxSize, MapEltJoinColumn, ListEltText, ListEltMaxSize, ListEltInList, MapEltCustomType, MapEltCustomTypeName, SetEltText, MapEltUserTypeMapping, SetEltUserTypeMapping,
            SetEltCustomType, SetEltCustomTypeName, ListEltCustomType, ListEltCustomTypeName, ListEltUserTypeMapping,
            RegMapCustomType, RegMapCustomTypeName, RegMapUserTypeMapping, RegSetCustomType, RegSetCustomTypeName, RegSetUserTypeMapping,
            RegListCustomType, RegListCustomTypeName, RegListUserTypeMapping
    )

    private Column elementColumn(Class<?> type, String property) {
        Collection collection = datastore.metadata.getCollectionBinding(type.name + '.' + property)
        collection.element.columnIterator.next() as Column
    }

    private Column indexColumn(Class<?> type, String property) {
        ((IndexedCollection) datastore.metadata.getCollectionBinding(type.name + '.' + property)).index.columnIterator.next() as Column
    }

    void "a map of strings keeps the default length without a mapping"() {
        expect:
        elementColumn(MapEltPlain, 'body').length == Column.DEFAULT_LENGTH
    }

    @Unroll
    void "maxSize of a #label bounds its size and leaves the length of its element column"() {
        expect:
        elementColumn(type, 'body').length == Column.DEFAULT_LENGTH

        where:
        label  | type
        'map'  | MapEltMaxSize
        'list' | ListEltMaxSize
    }

    void "a list that is within maxSize is saved, whatever the length of its element"() {
        when: 'one element of six characters, with maxSize 2: the number of elements is within it'
        ListEltMaxSize saved = null
        ListEltMaxSize.withNewTransaction {
            saved = new ListEltMaxSize(body: ['abcdef']).save(failOnError: true)
        }

        then:
        saved.id != null
    }

    void "an inList of lists is not an allowed value of the length of the elements"() {
        expect: 'the mapping was built with an inList whose allowed values are lists, and the column keeps its length'
        elementColumn(ListEltInList, 'body').length == Column.DEFAULT_LENGTH
    }

    @Unroll
    void "type: 'text' maps the elements of a #label as text"() {
        expect:
        elementColumn(type, 'body').value.typeName == 'text'

        where:
        label  | type
        'map'  | MapEltText
        'list' | ListEltText
        'set'  | SetEltText
    }

    void "a value longer than 255 characters is saved in a map whose elements are text"() {
        when:
        MapEltText saved = null
        MapEltText.withNewTransaction {
            saved = new MapEltText(body: [key: 'x' * 300]).save(failOnError: true)
        }

        then:
        saved.id != null
        MapEltText.withNewSession { MapEltText.get(saved.id).body.get('key').length() } == 300
    }

    void "a user collection type that a map names as the name of its class is its collection type"() {
        expect:
        datastore.metadata.getCollectionBinding(MapEltCustomTypeName.name + '.body').typeName == MapEltUserType.name
    }

    void "a join table column configuration names the element column of a map"() {
        expect:
        elementColumn(MapEltJoinColumn, 'body').name == 'body_value'
        elementColumn(MapEltJoinColumn, 'body').length == Column.DEFAULT_LENGTH
    }

    void "a user collection type that a map names is still its collection type"() {
        expect: 'the type is kept as the collection type, and the text type of another map is not taken for one'
        datastore.metadata.getCollectionBinding(MapEltCustomType.name + '.body').typeName == MapEltUserType.name
        datastore.metadata.getCollectionBinding(MapEltText.name + '.body').typeName == null
    }

    void "a user collection type registered with a user-type mapping is its collection type, for a map and for a set"() {
        expect:
        datastore.metadata.getCollectionBinding(MapEltUserTypeMapping.name + '.body').typeName == MapEltUserType.name
        datastore.metadata.getCollectionBinding(SetEltUserTypeMapping.name + '.tags').typeName == SetEltUserType.name
    }

    void "a user collection type is kept without loading its class by name"() {
        given: 'a context class loader that sees no class of the application, as in a thread of another module'
        ClassLoader original = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = new ClassLoader(null) { }

        when:
        HibernateDatastore other = new HibernateDatastore(MapEltCustomType)

        then: 'the mapping holds the class, so the type stays the collection type whichever loader is current'
        other.metadata.getCollectionBinding(MapEltCustomType.name + '.body').typeName == MapEltUserType.name

        cleanup:
        Thread.currentThread().contextClassLoader = original
        other?.close()
    }

    @Unroll
    void "a user collection type that a #kind names #how is its collection type, #registration"() {
        expect:
        datastore.metadata.getCollectionBinding(owner.name + '.' + property).typeName == collectionType.name

        where:
        [kind, how, owner, property, collectionType, registeredAsElementType, registration] << userCollectionTypeRows()
    }

    @Unroll
    void "a user collection type that a #kind names #how is its collection type, #registration, when the context class loader sees #sees"() {
        given: 'the class loader of the thread is the one of another module, as in a worker of a pool'
        ClassLoader original = Thread.currentThread().contextClassLoader
        if (isolated) {
            Thread.currentThread().contextClassLoader = new ClassLoader(null) { }
        }
        HibernateDatastore other = null

        when:
        other = new HibernateDatastore(owner)

        then: 'the class is resolved as Hibernate resolves it, whichever loader the thread has'
        other.metadata.getCollectionBinding(owner.name + '.' + property).typeName == collectionType.name

        cleanup:
        Thread.currentThread().contextClassLoader = original
        other?.close()

        where:
        [kind, how, owner, property, collectionType, registeredAsElementType, registration, isolated] <<
                userCollectionTypeRows().collectMany { List row -> [false, true].collect { boolean isolated -> row + [isolated] } }
        sees = isolated ? 'nothing of the application' : 'the application'
    }

    static final String DYNAMIC_TYPE = 'grails.gorm.tests.DynRegCollectionType'

    /** a class that only the loader that defines it can see, as a type of another module is */
    private static ClassLoader dynamicTypeLoader() {
        GroovyClassLoader loader = new GroovyClassLoader(MapElementColumnSpec.classLoader)
        loader.parseClass("package grails.gorm.tests\nclass DynRegCollectionType extends RegMapUserType { }\n")
        loader
    }

    private static boolean hibernateLoadsDynamicType(ClassLoader sessionFactoryLoader) {
        ClassLoader before = Thread.currentThread().contextClassLoader
        try {
            Thread.currentThread().contextClassLoader = sessionFactoryLoader
            return UserCollectionType.isAssignableFrom(ReflectHelper.classForName(DYNAMIC_TYPE))
        }
        catch (ClassNotFoundException ignored) {
            return false
        }
        finally {
            Thread.currentThread().contextClassLoader = before
        }
    }

    @Unroll
    void "a collection type whose name is also the type of an elements is kept exactly when Hibernate loads its class: #where"() {
        given: 'the loaders of the thread and the one the datastore is given decide what is visible, as in an application with its own loader'
        ClassLoader original = Thread.currentThread().contextClassLoader
        ClassLoader dynamic = dynamicTypeLoader()
        Thread.currentThread().contextClassLoader = threadLoader == 'dynamic' ? dynamic : original
        Map config = configLoader == 'dynamic' ? ['hibernate.classLoaders': dynamic] : [:]
        ClassLoader sessionFactoryLoader = configLoader == 'dynamic' ? dynamic : HibernateMappingContextConfiguration.classLoader

        when: 'the oracle is the lookup that Hibernate itself makes when it builds the collection type'
        boolean hibernateLoadsIt = hibernateLoadsDynamicType(sessionFactoryLoader)
        HibernateDatastore other = new HibernateDatastore(config, DynRegMap)

        then:
        hibernateLoadsIt == expectedLoaded
        other.metadata.getCollectionBinding(DynRegMap.name + '.body').typeName == (hibernateLoadsIt ? DYNAMIC_TYPE : null)

        cleanup:
        Thread.currentThread().contextClassLoader = original
        other?.close()

        where:
        where                                                       | threadLoader | configLoader | expectedLoaded
        'the class is visible to no loader that Hibernate uses'     | 'app'        | 'app'        | false
        'the class is visible only to the caller thread loader'     | 'dynamic'    | 'app'        | false
        'the class is visible to the loader the datastore is given' | 'app'        | 'dynamic'    | true
    }

    @Unroll
    void "a collection type given as a class is kept exactly when Hibernate loads its class: #where"() {
        given: 'the mapping holds the class itself, which the loader of the datastore may not be able to resolve by its name'
        ClassLoader original = Thread.currentThread().contextClassLoader
        ClassLoader dynamic = dynamicTypeLoader()
        DynRegMapClass.collectionType = dynamic.loadClass(DYNAMIC_TYPE)
        Thread.currentThread().contextClassLoader = threadLoader == 'dynamic' ? dynamic : original
        Map config = configLoader == 'dynamic' ? ['hibernate.classLoaders': dynamic] : [:]
        ClassLoader sessionFactoryLoader = configLoader == 'dynamic' ? dynamic : HibernateMappingContextConfiguration.classLoader

        when: 'the oracle is the lookup that Hibernate itself makes when it builds the collection type'
        boolean hibernateLoadsIt = hibernateLoadsDynamicType(sessionFactoryLoader)
        HibernateDatastore other = new HibernateDatastore(config, DynRegMapClass)

        then: 'a class that Hibernate cannot load is the type of the elements, and the session factory is built'
        hibernateLoadsIt == expectedLoaded
        other.metadata.getCollectionBinding(DynRegMapClass.name + '.body').typeName == (hibernateLoadsIt ? DYNAMIC_TYPE : null)

        cleanup:
        Thread.currentThread().contextClassLoader = original
        DynRegMapClass.collectionType = null
        other?.close()

        where:
        where                                                       | threadLoader | configLoader | expectedLoaded
        'the class is visible to no loader that Hibernate uses'     | 'app'        | 'app'        | false
        'the class is visible only to the caller thread loader'     | 'dynamic'    | 'app'        | false
        'the class is visible to the loader the datastore is given' | 'app'        | 'dynamic'    | true
    }

    private static List userCollectionTypeRows() {
        List rows = []
        [
            [kind: 'map', property: 'body', plain: [MapEltCustomType, MapEltCustomTypeName, MapEltUserTypeMapping], plainType: MapEltUserType,
             registered: [RegMapCustomType, RegMapCustomTypeName, RegMapUserTypeMapping], registeredType: RegMapUserType],
            [kind: 'set', property: 'tags', plain: [SetEltCustomType, SetEltCustomTypeName, SetEltUserTypeMapping], plainType: SetEltUserType,
             registered: [RegSetCustomType, RegSetCustomTypeName, RegSetUserTypeMapping], registeredType: RegSetUserType],
            [kind: 'list', property: 'body', plain: [ListEltCustomType, ListEltCustomTypeName, ListEltUserTypeMapping], plainType: ListEltUserType,
             registered: [RegListCustomType, RegListCustomTypeName, RegListUserTypeMapping], registeredType: RegListUserType],
        ].each { Map layout ->
            ['as a class', 'as the name of a class', 'with a user-type mapping'].eachWithIndex { String how, int i ->
                rows << [layout.kind, how, layout.plain[i], layout.property, layout.plainType, false, 'when its name is not registered']
                rows << [layout.kind, how, layout.registered[i], layout.property, layout.registeredType, true, 'also when its name is registered as the type of an element']
            }
        }
        rows
    }

    void "the key column of a map is not changed by the mapping of its values"() {
        expect:
        indexColumn(MapEltText, 'body').length == Column.DEFAULT_LENGTH
        indexColumn(MapEltMaxSize, 'body').length == Column.DEFAULT_LENGTH
    }
}

@Entity
class MapEltPlain {
    Map<String, String> body
}

@Entity
class MapEltText {
    Map<String, String> body

    static mapping = {
        body type: 'text'
    }
}

@Entity
class MapEltMaxSize {
    Map<String, String> body

    static constraints = {
        body maxSize: 2
    }
}

@Entity
class MapEltJoinColumn {
    Map<String, String> body

    static mapping = {
        body joinTable: [column: 'body_value']
    }
}

@Entity
class SetEltText {
    Set<String> body

    static hasMany = [body: String]

    static mapping = {
        body type: 'text'
    }
}

@Entity
class MapEltCustomTypeName {
    Map<String, String> body

    static mapping = {
        body type: 'grails.gorm.tests.MapEltUserType'
    }
}

@Entity
class MapEltCustomType {
    Map<String, String> body

    static mapping = {
        body type: MapEltUserType
    }
}

@Entity
class MapEltUserTypeMapping {
    Map<String, String> body

    static mapping = {
        'user-type'(type: MapEltUserType, class: Map)
    }
}

@Entity
class SetEltUserTypeMapping {
    Set<String> tags
    static hasMany = [tags: String]

    static mapping = {
        'user-type'(type: SetEltUserType, class: Set)
    }
}

class SetEltUserType implements UserCollectionType, Serializable {

    PersistentCollection instantiate(SharedSessionContractImplementor session, CollectionPersister persister) {
        new PersistentSet(session)
    }

    PersistentCollection wrap(SharedSessionContractImplementor session, Object collection) {
        new PersistentSet(session, (Set) collection)
    }

    Iterator getElementsIterator(Object collection) {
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
        new HashSet()
    }
}

class MapEltUserType implements UserCollectionType, Serializable {

    PersistentCollection instantiate(SharedSessionContractImplementor session, CollectionPersister persister) {
        new PersistentMap(session)
    }

    PersistentCollection wrap(SharedSessionContractImplementor session, Object collection) {
        new PersistentMap(session, (Map) collection)
    }

    Iterator getElementsIterator(Object collection) {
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
        new HashMap()
    }
}

@Entity
class ListEltText {
    List<String> body
    static hasMany = [body: String]

    static mapping = {
        body type: 'text'
    }
}

@Entity
class ListEltMaxSize {
    List<String> body
    static hasMany = [body: String]

    static constraints = {
        body maxSize: 2
    }
}

@Entity
class ListEltInList {
    List<String> body
    static hasMany = [body: String]

    static constraints = {
        body inList: [['a'], ['b']]
    }
}

@Entity
class SetEltCustomType {
    Set<String> tags
    static hasMany = [tags: String]

    static mapping = {
        tags type: SetEltUserType
    }
}

@Entity
class SetEltCustomTypeName {
    Set<String> tags
    static hasMany = [tags: String]

    static mapping = {
        tags type: 'grails.gorm.tests.SetEltUserType'
    }
}

@Entity
class ListEltCustomType {
    List<String> body
    static hasMany = [body: String]

    static mapping = {
        body type: ListEltUserType
    }
}

@Entity
class ListEltCustomTypeName {
    List<String> body
    static hasMany = [body: String]

    static mapping = {
        body type: 'grails.gorm.tests.ListEltUserType'
    }
}

@Entity
class ListEltUserTypeMapping {
    List<String> body
    static hasMany = [body: String]

    static mapping = {
        'user-type'(type: ListEltUserType, class: List)
    }
}

class ListEltUserType implements UserCollectionType, Serializable {

    PersistentCollection instantiate(SharedSessionContractImplementor session, CollectionPersister persister) {
        new PersistentList(session)
    }

    PersistentCollection wrap(SharedSessionContractImplementor session, Object collection) {
        new PersistentList(session, (List) collection)
    }

    Iterator getElementsIterator(Object collection) {
        ((List) collection).iterator()
    }

    boolean contains(Object collection, Object entity) {
        ((List) collection).contains(entity)
    }

    Object indexOf(Object collection, Object entity) {
        ((List) collection).indexOf(entity)
    }

    Object replaceElements(Object original, Object target, CollectionPersister persister, Object owner, Map copyCache,
                           SharedSessionContractImplementor session) {
        ((List) target).clear()
        ((List) target).addAll((List) original)
        target
    }

    Object instantiate(int anticipatedSize) {
        new ArrayList()
    }
}

class RegMapUserType extends MapEltUserType {
}

class RegSetUserType extends SetEltUserType {
}

class RegListUserType extends ListEltUserType {
}

class EltTypeContributor implements TypeContributor {
    @Override
    void contribute(TypeContributions typeContributions, ServiceRegistry serviceRegistry) {
        typeContributions.contributeType(StringType.INSTANCE, RegMapUserType.name, RegSetUserType.name, RegListUserType.name, MapElementColumnSpec.DYNAMIC_TYPE)
    }
}

@Entity
class RegMapCustomType {
    Map<String, String> body

    static mapping = {
        body type: RegMapUserType
    }
}

@Entity
class RegMapCustomTypeName {
    Map<String, String> body

    static mapping = {
        body type: 'grails.gorm.tests.RegMapUserType'
    }
}

@Entity
class RegMapUserTypeMapping {
    Map<String, String> body

    static mapping = {
        'user-type'(type: RegMapUserType, class: Map)
    }
}

@Entity
class RegSetCustomType {
    Set<String> tags
    static hasMany = [tags: String]

    static mapping = {
        tags type: RegSetUserType
    }
}

@Entity
class RegSetCustomTypeName {
    Set<String> tags
    static hasMany = [tags: String]

    static mapping = {
        tags type: 'grails.gorm.tests.RegSetUserType'
    }
}

@Entity
class RegSetUserTypeMapping {
    Set<String> tags
    static hasMany = [tags: String]

    static mapping = {
        'user-type'(type: RegSetUserType, class: Set)
    }
}

@Entity
class RegListCustomType {
    List<String> body
    static hasMany = [body: String]

    static mapping = {
        body type: RegListUserType
    }
}

@Entity
class RegListCustomTypeName {
    List<String> body
    static hasMany = [body: String]

    static mapping = {
        body type: 'grails.gorm.tests.RegListUserType'
    }
}

@Entity
class RegListUserTypeMapping {
    List<String> body
    static hasMany = [body: String]

    static mapping = {
        'user-type'(type: RegListUserType, class: List)
    }
}

@Entity
class DynRegMapClass {
    static Class collectionType

    Map<String, String> body

    static mapping = {
        body type: DynRegMapClass.collectionType
    }
}

@Entity
class DynRegMap {
    Map<String, String> body

    static mapping = {
        body type: 'grails.gorm.tests.DynRegCollectionType'
    }
}
