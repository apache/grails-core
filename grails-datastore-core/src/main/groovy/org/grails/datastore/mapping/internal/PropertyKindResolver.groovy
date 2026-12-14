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

import groovy.transform.CompileStatic

import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.Basic
import org.grails.datastore.mapping.model.types.Embedded
import org.grails.datastore.mapping.model.types.EmbeddedCollection
import org.grails.datastore.mapping.model.types.ToMany
import org.grails.datastore.mapping.model.types.ToOne

/**
 * <p><strong>Internal API. Do not use it from application or plugin code.</strong> It is public only because the
 * datastore modules that share it are separate artifacts. It carries no compatibility promise, and it can change or be
 * removed in any release, including a patch release, without a deprecation period.</p>
 *
 * <p>Decides what a property name in a criterion means for an entity, so that every datastore that translates a
 * criterion asks one place. It reads the entity and nothing else: it renders nothing, joins nothing, and never throws
 * for a name it does not know. The caller decides what an {@link PropertyKind#UNKNOWN unknown} name does.</p>
 *
 * <p>A path is only as deep as its first segment: the rest is not checked against the target, so {@code team.nosuch} is
 * a path through {@code team}, and the caller finds out that the target has no such property when it resolves the rest. A
 * path through a collection of basic values, which has no entity to resolve against, is {@link PropertyKind#UNKNOWN}.</p>
 *
 * <p>A name is, in this order: an identifier name of the entity; a path whose first segment is an association or an
 * embedded value of the entity and whose rest is what is left after the first dot; or a property of the entity, whose kind
 * follows its type. A path through an embedded value is read before the entity is asked for the name, because the entity
 * answers a name such as {@code address.city} with the property of the embedded value, and the caller needs to know that the
 * name goes through the embedded value. The rest is not resolved further: a path of three segments is a path through the first segment, and
 * the caller resolves the rest against {@link PropertyResolution#getTarget() the target entity}.</p>
 *
 * @since 10.0
 */
@CompileStatic
final class PropertyKindResolver {

    private PropertyKindResolver() {
    }

    /**
     * @param entity the entity the criterion is on
     * @param name the name in the criterion, which can be dotted
     * @return what the name means; never null
     */
    static PropertyResolution resolve(PersistentEntity entity, String name) {
        if (entity == null || name == null || name.isEmpty()) {
            return new PropertyResolution(PropertyKind.UNKNOWN, name, null, null, null)
        }
        if (isIdentity(entity, name)) {
            return new PropertyResolution(PropertyKind.IDENTITY, name, identityProperty(entity, name), null, null)
        }
        int dot = name.indexOf('.')
        if (dot > 0 && dot < name.length() - 1) {
            String first = name.substring(0, dot)
            String rest = name.substring(dot + 1)
            PersistentProperty through = entity.getPropertyByName(first)
            if (through instanceof Embedded || through instanceof EmbeddedCollection) {
                return new PropertyResolution(PropertyKind.EMBEDDED_PATH, first, through, rest, associatedEntity(through))
            }
            PersistentEntity target = through instanceof Association ? associatedEntity(through) : null
            if (target != null) {
                boolean id = isIdentity(target, rest)
                return new PropertyResolution(id ? PropertyKind.ASSOCIATION_ID : PropertyKind.ASSOCIATION_PATH, first, through, rest, target)
            }
        }
        PersistentProperty property = entity.getPropertyByName(name)
        if (property != null) {
            return new PropertyResolution(kindOf(property), name, property, null, associatedEntity(property))
        }
        new PropertyResolution(PropertyKind.UNKNOWN, name, null, null, null)
    }

    private static boolean isIdentity(PersistentEntity entity, String name) {
        entity.isIdentityName(name) || compositePart(entity, name) != null
    }

    /** the property of a simple identifier, or of one part of a composite identifier; null for the name {@code id} of a composite one */
    private static PersistentProperty identityProperty(PersistentEntity entity, String name) {
        compositePart(entity, name) ?: entity.getPropertyByName(name)
    }

    private static PersistentProperty compositePart(PersistentEntity entity, String name) {
        PersistentProperty[] composite = entity.getCompositeIdentity()
        composite == null ? null : composite.find { PersistentProperty part -> part.name == name }
    }

    private static PropertyKind kindOf(PersistentProperty property) {
        if (property instanceof Embedded || property instanceof EmbeddedCollection) {
            return PropertyKind.EMBEDDED
        }
        if (property instanceof Basic) {
            return PropertyKind.BASIC_COLLECTION
        }
        if (property instanceof ToMany) {
            return PropertyKind.TO_MANY
        }
        if (property instanceof ToOne) {
            return PropertyKind.TO_ONE
        }
        PropertyKind.PLAIN
    }

    private static PersistentEntity associatedEntity(PersistentProperty property) {
        property instanceof Association ? ((Association) property).associatedEntity : null
    }
}
