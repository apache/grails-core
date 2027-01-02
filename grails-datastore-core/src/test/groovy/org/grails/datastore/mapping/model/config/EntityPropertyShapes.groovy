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

import grails.gorm.annotation.Entity

/*
 * Entities for EntityPropertyShapesSpec. Each ShapePet* class maps a to-one association to ShapeOwner,
 * which has a collection of it, and adds one more member of a type that can hold a ShapeOwner, in one
 * of the shapes a class can declare a property in. Whether the association is mapped as bidirectional
 * depends on whether that member counts as a second property of the owner's type.
 */

interface ShapeOwnerLike {
}

@Entity
class ShapeOwner implements ShapeOwnerLike {
    Long id
    String name
    Set petsPlain
    Set petsTwoProperties
    Set petsTransient
    Set petsGetterOnly
    Set petsWriteOnly
    Set petsStaticSetter
    Set petsStaticGetter
    Set petsInterfaceTyped
    Set petsObjectTyped
    Set petsTrait
    Set petsTraitWriteOnly
    Set petsGeneric
    Set petsPlainAccessor
    Set petsOverloadedSetter
    Set petsCovariant
    Set petsDefaultMethod
    Set petsInherited
    Set petsBoolean

    static hasMany = [
            petsPlain           : ShapePetPlain,
            petsTwoProperties   : ShapePetTwoProperties,
            petsTransient       : ShapePetTransient,
            petsGetterOnly      : ShapePetGetterOnly,
            petsWriteOnly       : ShapePetWriteOnly,
            petsStaticSetter    : ShapePetStaticSetter,
            petsStaticGetter    : ShapePetStaticGetter,
            petsInterfaceTyped  : ShapePetInterfaceTyped,
            petsObjectTyped     : ShapePetObjectTyped,
            petsTrait           : ShapePetTrait,
            petsTraitWriteOnly  : ShapePetTraitWriteOnly,
            petsGeneric         : ShapePetGeneric,
            petsPlainAccessor   : ShapePetPlainAccessor,
            petsOverloadedSetter: ShapePetOverloadedSetter,
            petsCovariant       : ShapePetCovariant,
            petsDefaultMethod   : ShapePetDefaultMethod,
            petsInherited       : ShapePetInheritedChild,
            petsBoolean         : ShapePetBoolean
    ]
}

@Entity
class ShapePetPlain {
    Long id
    ShapeOwner owner
}

@Entity
class ShapePetTwoProperties {
    Long id
    ShapeOwner owner
    ShapeOwner previousOwner
}

@Entity
class ShapePetTransient {
    Long id
    ShapeOwner owner
    ShapeOwner cachedOwner

    static transients = ['cachedOwner']
}

@Entity
class ShapePetGetterOnly {
    Long id
    ShapeOwner owner

    ShapeOwner getPrimaryOwner() {
        owner
    }
}

@Entity
class ShapePetWriteOnly {
    Long id
    ShapeOwner owner

    void setFormerOwner(ShapeOwner formerOwner) {
    }
}

@Entity
class ShapePetStaticSetter {
    Long id
    ShapeOwner owner

    static void setDefaultOwner(ShapeOwner defaultOwner) {
    }
}

@Entity
class ShapePetStaticGetter {
    Long id
    ShapeOwner owner

    static ShapeOwner getTemplateOwner() {
        null
    }
}

@Entity
class ShapePetInterfaceTyped {
    Long id
    ShapeOwner owner
    ShapeOwnerLike likeOwner

    static transients = ['likeOwner']
}

@Entity
class ShapePetObjectTyped {
    Long id
    ShapeOwner owner
    Object anything

    static transients = ['anything']
}

trait ShapeTrusteeTrait {
    ShapeOwner trustee
}

@Entity
class ShapePetTrait implements ShapeTrusteeTrait {
    Long id
    ShapeOwner owner
}

trait ShapeAuditorTrait {
    void setAuditor(ShapeOwner auditor) {
    }
}

@Entity
class ShapePetTraitWriteOnly implements ShapeAuditorTrait {
    Long id
    ShapeOwner owner
}

abstract class ShapeHolder<T> {
    T holder
}

@Entity
class ShapePetGeneric extends ShapeHolder<ShapeOwner> {
    Long id
    ShapeOwner owner

    static transients = ['holder']
}

@Entity
class ShapePetPlainAccessor {
    Long id
    ShapeOwner owner
    private ShapeOwner chief

    ShapeOwner chief() {
        chief
    }
}

@Entity
class ShapePetOverloadedSetter {
    Long id
    ShapeOwner guardian

    void setGuardian(String guardianName) {
    }
}

abstract class ShapeKeeperBase {
    abstract Object getKeeper()
}

@Entity
class ShapePetCovariant extends ShapeKeeperBase {
    Long id
    ShapeOwner keeper
}

interface ShapeSponsored {
    default ShapeOwner getSponsor() {
        null
    }
}

@Entity
class ShapePetDefaultMethod implements ShapeSponsored {
    Long id
    ShapeOwner owner
}

@Entity
class ShapePetInheritedParent {
    Long id
    ShapeOwner owner
}

@Entity
class ShapePetInheritedChild extends ShapePetInheritedParent {
    ShapeOwner stepOwner

    static transients = ['stepOwner']
}

@Entity
class ShapePetBoolean {
    Long id
    ShapeOwner owner
    boolean active
    Boolean vaccinated

    String getURL() {
        null
    }
}

/*
 * Two entities related both ways by two properties, resolved by mappedBy and by the convention that
 * names the property after the class.
 */

@Entity
class ShapeLibrary {
    Long id
    Set books
    Set archivedBooks

    static hasMany = [books: ShapeBook, archivedBooks: ShapeBook]
    static mappedBy = [books: 'library', archivedBooks: 'archive']
}

@Entity
class ShapeBook {
    Long id
    ShapeLibrary library
    ShapeLibrary archive
}

@Entity
class ShapeTeam {
    Long id
    Set players

    static hasMany = [players: ShapePlayer]
}

@Entity
class ShapePlayer {
    Long id
    ShapeTeam shapeTeam
    ShapeTeam formerTeam
}

@Entity
class ShapeFace {
    Long id
    ShapeNose nose

    static hasOne = [nose: ShapeNose]
}

@Entity
class ShapeNose {
    Long id
    ShapeFace face

    static belongsTo = [face: ShapeFace]
}
