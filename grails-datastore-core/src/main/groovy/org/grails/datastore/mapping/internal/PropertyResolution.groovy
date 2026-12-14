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

/**
 * <p><strong>Internal API. Do not use it from application or plugin code.</strong> It carries no compatibility promise,
 * and it can change or be removed in any release, including a patch release, without a deprecation period.</p>
 *
 * <p>What {@link PropertyKindResolver} found for a name: its kind, the property the name starts at (the whole name
 * for a name that is a property, the first segment for a path, and the name itself for an unknown one), the rest of
 * a path after its first dot, and the entity of the association or embedded value the name goes through.</p>
 *
 * @since 10.0
 */
@CompileStatic
final class PropertyResolution {

    /** what the name means */
    final PropertyKind kind

    /** the name, or the first segment of a path */
    final String name

    /** the property the name starts at; null for an unknown name, and for the name {@code id} of a composite identifier */
    final PersistentProperty property

    /** what follows the first dot of a path; null when the name is not a path */
    final String rest

    /** the entity of the association or embedded value; null for a plain property, the identifier and an unknown name */
    final PersistentEntity target

    PropertyResolution(PropertyKind kind, String name, PersistentProperty property, String rest, PersistentEntity target) {
        this.kind = kind
        this.name = name
        this.property = property
        this.rest = rest
        this.target = target
    }

    @Override
    String toString() {
        "PropertyResolution(${kind}, ${name}${rest == null ? '' : ', rest ' + rest})"
    }
}
