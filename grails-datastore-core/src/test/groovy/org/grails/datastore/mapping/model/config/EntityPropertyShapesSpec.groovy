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
package org.grails.datastore.mapping.model.config

import java.beans.BeanInfo
import java.util.concurrent.ConcurrentHashMap

import spock.lang.Specification

import org.springframework.beans.BeanInfoFactory
import org.springframework.beans.CachedIntrospectionResults
import org.springframework.validation.Errors

import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.ToOne

/**
 * Pins how GORM maps the associations of entities whose classes declare properties in each of the
 * shapes in {@code EntityPropertyShapes.groovy}, and what {@link PersistentEntity#hasProperty} answers
 * for them. The expected values were recorded from the mapping as it was when GORM asked Spring's
 * {@code BeanUtils} for the properties of a class; GORM now reads them itself, and maps and answers
 * the same. Each {@code ShapePet*} class adds to a to-one association with {@link ShapeOwner}, which
 * has a collection of it, one member of a type that can hold a {@code ShapeOwner}: the association is
 * bidirectional only when that member is not a second property of the owner's type.
 */
class EntityPropertyShapesSpec extends Specification {

    private static final List<String> EXPECTED_MAPPING = [
            'ShapeBook.archive: ManyToOneWithMapping -> ShapeLibrary bidirectional=true owningSide=false referenced=archivedBooks foreignKeyInChild=false',
            'ShapeBook.library: ManyToOneWithMapping -> ShapeLibrary bidirectional=true owningSide=false referenced=books foreignKeyInChild=false',
            'ShapeBook.version: SimpleWithMapping',
            'ShapeFace.nose: OneToOneWithMapping -> ShapeNose bidirectional=true owningSide=true referenced=face foreignKeyInChild=true',
            'ShapeFace.version: SimpleWithMapping',
            'ShapeLibrary.archivedBooks: OneToManyWithMapping -> ShapeBook bidirectional=true owningSide=false referenced=archive',
            'ShapeLibrary.books: OneToManyWithMapping -> ShapeBook bidirectional=true owningSide=false referenced=library',
            'ShapeLibrary.version: SimpleWithMapping',
            'ShapeNose.face: OneToOneWithMapping -> ShapeFace bidirectional=true owningSide=false referenced=nose foreignKeyInChild=false',
            'ShapeNose.version: SimpleWithMapping',
            'ShapeOwner.name: SimpleWithMapping',
            'ShapeOwner.petsBoolean: OneToManyWithMapping -> ShapePetBoolean bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsCovariant: OneToManyWithMapping -> ShapePetCovariant bidirectional=true owningSide=false referenced=keeper',
            'ShapeOwner.petsDefaultMethod: OneToManyWithMapping -> ShapePetDefaultMethod bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsGeneric: OneToManyWithMapping -> ShapePetGeneric bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsGetterOnly: OneToManyWithMapping -> ShapePetGetterOnly bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsInherited: OneToManyWithMapping -> ShapePetInheritedChild bidirectional=true owningSide=false referenced=stepOwner',
            'ShapeOwner.petsInterfaceTyped: OneToManyWithMapping -> ShapePetInterfaceTyped bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsObjectTyped: OneToManyWithMapping -> ShapePetObjectTyped bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsOverloadedSetter: OneToManyWithMapping -> ShapePetOverloadedSetter bidirectional=false owningSide=false referenced=null',
            'ShapeOwner.petsPlain: OneToManyWithMapping -> ShapePetPlain bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsPlainAccessor: OneToManyWithMapping -> ShapePetPlainAccessor bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsStaticGetter: OneToManyWithMapping -> ShapePetStaticGetter bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsStaticSetter: OneToManyWithMapping -> ShapePetStaticSetter bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsTrait: OneToManyWithMapping -> ShapePetTrait bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsTraitWriteOnly: OneToManyWithMapping -> ShapePetTraitWriteOnly bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsTransient: OneToManyWithMapping -> ShapePetTransient bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsTwoProperties: OneToManyWithMapping -> ShapePetTwoProperties bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.petsWriteOnly: OneToManyWithMapping -> ShapePetWriteOnly bidirectional=true owningSide=false referenced=owner',
            'ShapeOwner.version: SimpleWithMapping',
            'ShapePetBoolean.active: SimpleWithMapping',
            'ShapePetBoolean.owner: ManyToOneWithMapping -> ShapeOwner bidirectional=true owningSide=false referenced=petsBoolean foreignKeyInChild=false',
            'ShapePetBoolean.vaccinated: SimpleWithMapping',
            'ShapePetBoolean.version: SimpleWithMapping',
            'ShapePetCovariant.keeper: ManyToOneWithMapping -> ShapeOwner bidirectional=true owningSide=false referenced=petsCovariant foreignKeyInChild=false',
            'ShapePetCovariant.version: SimpleWithMapping',
            'ShapePetDefaultMethod.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetDefaultMethod.version: SimpleWithMapping',
            'ShapePetGeneric.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetGeneric.version: SimpleWithMapping',
            'ShapePetGetterOnly.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetGetterOnly.version: SimpleWithMapping',
            'ShapePetInheritedChild.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetInheritedChild.version: SimpleWithMapping',
            'ShapePetInheritedParent.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetInheritedParent.version: SimpleWithMapping',
            'ShapePetInterfaceTyped.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetInterfaceTyped.version: SimpleWithMapping',
            'ShapePetObjectTyped.owner: ManyToOneWithMapping -> ShapeOwner bidirectional=true owningSide=false referenced=petsObjectTyped foreignKeyInChild=false',
            'ShapePetObjectTyped.version: SimpleWithMapping',
            'ShapePetOverloadedSetter.version: SimpleWithMapping',
            'ShapePetPlain.owner: ManyToOneWithMapping -> ShapeOwner bidirectional=true owningSide=false referenced=petsPlain foreignKeyInChild=false',
            'ShapePetPlain.version: SimpleWithMapping',
            'ShapePetPlainAccessor.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetPlainAccessor.version: SimpleWithMapping',
            'ShapePetStaticGetter.owner: ManyToOneWithMapping -> ShapeOwner bidirectional=true owningSide=false referenced=petsStaticGetter foreignKeyInChild=false',
            'ShapePetStaticGetter.version: SimpleWithMapping',
            'ShapePetStaticSetter.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetStaticSetter.version: SimpleWithMapping',
            'ShapePetTrait.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetTrait.trustee: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetTrait.version: SimpleWithMapping',
            'ShapePetTraitWriteOnly.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetTraitWriteOnly.version: SimpleWithMapping',
            'ShapePetTransient.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetTransient.version: SimpleWithMapping',
            'ShapePetTwoProperties.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetTwoProperties.previousOwner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetTwoProperties.version: SimpleWithMapping',
            'ShapePetWriteOnly.owner: OneToOneWithMapping -> ShapeOwner bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePetWriteOnly.version: SimpleWithMapping',
            'ShapePlayer.formerTeam: OneToOneWithMapping -> ShapeTeam bidirectional=false owningSide=false referenced=null foreignKeyInChild=false',
            'ShapePlayer.shapeTeam: ManyToOneWithMapping -> ShapeTeam bidirectional=true owningSide=false referenced=players foreignKeyInChild=false',
            'ShapePlayer.version: SimpleWithMapping',
            'ShapeTeam.players: OneToManyWithMapping -> ShapePlayer bidirectional=true owningSide=false referenced=shapeTeam',
            'ShapeTeam.version: SimpleWithMapping'
    ]

    /** What every entity answers, between the properties of its own before and after these. */
    private static final List<String> EVERY_ENTITY = ['id: Long', 'version: Long', 'class: Class', 'metaClass: MetaClass',
                                                      'errors: Errors', 'dirty: boolean', 'attached: boolean',
                                                      'dirtyPropertyNames: List']

    private static final Map<String, List<List<String>>> EXPECTED_HAS_PROPERTY = [
            'ShapeBook': [[], ['library: ShapeLibrary']],
            'ShapeFace': [[], ['nose: ShapeNose']],
            'ShapeLibrary': [[], ['books: Set']],
            'ShapeNose': [[], ['face: ShapeFace']],
            'ShapeOwner': [[], ['name: String', 'petsPlain: Set']],
            'ShapePetBoolean': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'active: boolean', 'vaccinated: Boolean', 'URL: String', 'uRL: String'], []],
            'ShapePetCovariant': [['keeper: ShapeOwner'], []],
            'ShapePetDefaultMethod': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'sponsor: ShapeOwner'], []],
            'ShapePetGeneric': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'holder: ShapeOwner'], []],
            'ShapePetGetterOnly': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'primaryOwner: ShapeOwner'], []],
            'ShapePetInheritedChild': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'stepOwner: ShapeOwner'], []],
            'ShapePetInheritedParent': [['owner: ShapeOwner', 'Owner: ShapeOwner'], []],
            'ShapePetInterfaceTyped': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'likeOwner: ShapeOwnerLike'], []],
            'ShapePetObjectTyped': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'anything: Object'], []],
            'ShapePetOverloadedSetter': [['guardian: ShapeOwner'], []],
            'ShapePetPlain': [['owner: ShapeOwner', 'Owner: ShapeOwner'], []],
            'ShapePetPlainAccessor': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'chief: ShapeOwner'], []],
            'ShapePetStaticGetter': [['owner: ShapeOwner', 'Owner: ShapeOwner'], []],
            'ShapePetStaticSetter': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'defaultOwner: ShapeOwner'], []],
            'ShapePetTrait': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'trustee: ShapeOwner'], []],
            'ShapePetTraitWriteOnly': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'auditor: ShapeOwner'], []],
            'ShapePetTransient': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'cachedOwner: ShapeOwner'], []],
            'ShapePetTwoProperties': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'previousOwner: ShapeOwner'], []],
            'ShapePetWriteOnly': [['owner: ShapeOwner', 'Owner: ShapeOwner', 'formerOwner: ShapeOwner'], []],
            'ShapePlayer': [[], ['shapeTeam: ShapeTeam', 'formerTeam: ShapeTeam']],
            'ShapeTeam': [[], []]
    ]

    private static final List<String> NAMES = ['owner', 'Owner', 'OWNER', 'previousOwner', 'cachedOwner', 'primaryOwner', 'formerOwner',
                                               'defaultOwner', 'templateOwner', 'likeOwner', 'anything', 'trustee', 'auditor', 'holder',
                                               'chief', 'guardian', 'keeper', 'sponsor', 'stepOwner', 'active', 'vaccinated', 'URL', 'uRL',
                                               'url', 'id', 'version', 'class', 'metaClass', 'errors', 'dirty', 'attached', 'properties',
                                               'dirtyPropertyNames', 'name', 'petsPlain', 'books', 'library', 'shapeTeam', 'formerTeam',
                                               'face', 'nose', 'nonexistent', '', null]

    private static final List<Class> TYPES = [ShapeOwner, ShapeOwnerLike, Object, Long, boolean, Boolean, String, Class, MetaClass,
                                              Errors, List, Map, Set, ShapeLibrary, ShapeTeam, ShapeFace, ShapeNose]

    void 'maps the associations of each shape of property as before'() {
        expect:
        signature(mappingContext()) == EXPECTED_MAPPING
    }

    void 'finds the properties of each shape by name and type as before'() {
        given:
        MappingContext context = mappingContext()

        expect:
        context.persistentEntities*.javaClass*.simpleName.sort() == EXPECTED_HAS_PROPERTY.keySet().sort()
        for (PersistentEntity entity in context.persistentEntities) {
            List<List<String>> expected = EXPECTED_HAS_PROPERTY[entity.javaClass.simpleName]
            assert propertiesFound(entity) == expected[0] + EVERY_ENTITY + expected[1]
        }
    }

    void 'maps the entities and answers hasProperty without Spring introspecting their classes'() {
        given: 'Spring has forgotten every class it introspected'
        CachedIntrospectionResults.clearClassLoader(ShapeOwner.classLoader)
        RecordingBeanInfoFactory.clear()

        when:
        MappingContext context = mappingContext()
        context.persistentEntities.each { PersistentEntity entity -> entity.hasProperty('owner', ShapeOwner) }

        then: 'the BeanInfoFactory Spring asks first, for every class it introspects, was not asked for one'
        !RecordingBeanInfoFactory.introspected().any { Class type -> type.name.startsWith("${ShapeOwner.package.name}.Shape") }
    }

    static MappingContext mappingContext() {
        KeyValueMappingContext context = new KeyValueMappingContext('test')
        context.syntaxStrategy = new GormMappingConfigurationStrategy(context.mappingFactory)
        context.addPersistentEntities(ShapeOwner, ShapeLibrary, ShapeTeam, ShapeFace, ShapePetInheritedParent, ShapePetInheritedChild)
        context
    }

    private static List<String> signature(MappingContext context) {
        List<String> lines = []
        for (PersistentEntity entity in context.persistentEntities.sort { it.name }) {
            for (PersistentProperty property in entity.persistentProperties.sort { it.name }) {
                String line = "${entity.javaClass.simpleName}.${property.name}: ${property.getClass().simpleName}"
                if (property instanceof Association) {
                    Association association = (Association) property
                    line += " -> ${association.associatedEntity?.javaClass?.simpleName} bidirectional=${association.bidirectional}" +
                            " owningSide=${association.owningSide} referenced=${association.referencedPropertyName}"
                    if (property instanceof ToOne) {
                        line += " foreignKeyInChild=${((ToOne) property).foreignKeyInChild}"
                    }
                }
                lines << line.toString()
            }
        }
        lines
    }

    private static List<String> propertiesFound(PersistentEntity entity) {
        List<String> lines = []
        for (String name in NAMES) {
            List<String> matching = TYPES.findAll { Class type -> entity.hasProperty(name, type) }*.simpleName
            if (matching) {
                lines << "${name}: ${matching.join(',')}".toString()
            }
        }
        lines
    }

    /**
     * Registered in this module's test {@code META-INF/spring.factories}, so Spring asks it first for
     * every class it introspects. It keeps the class and leaves the answer to Spring.
     */
    static class RecordingBeanInfoFactory implements BeanInfoFactory {

        private static final Set<Class<?>> INTROSPECTED = Collections.newSetFromMap(new ConcurrentHashMap<Class<?>, Boolean>())

        static void clear() {
            INTROSPECTED.clear()
        }

        static Set<Class<?>> introspected() {
            new HashSet<>(INTROSPECTED)
        }

        @Override
        BeanInfo getBeanInfo(Class<?> beanClass) {
            INTROSPECTED << beanClass
            null
        }
    }
}
