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

/**
 * <p><strong>Internal API. Do not use it from application or plugin code.</strong> It is public only because the
 * datastore modules that share it are separate artifacts. It carries no compatibility promise, and it can change or be
 * removed in any release, including a patch release, without a deprecation period.</p>
 *
 * <p>What a property name in a criterion means for an entity.</p>
 *
 * @since 10.0
 */
@CompileStatic
enum PropertyKind {

    /** the identifier of the entity, or a property of a composite identifier */
    IDENTITY,

    /** a simple property of the entity: a number, a string, a date, an enum */
    PLAIN,

    /** a to-one association, named by itself: {@code team} */
    TO_ONE,

    /** a to-many association or a collection of entities, named by itself: {@code members} */
    TO_MANY,

    /** a collection of basic values, named by itself: {@code tags} */
    BASIC_COLLECTION,

    /** an embedded value, or a collection of them, named by itself: {@code address} */
    EMBEDDED,

    /** the identifier of an associated entity, written through the association: {@code team.id} */
    ASSOCIATION_ID,

    /** another property of an associated entity, written through the association: {@code team.name} */
    ASSOCIATION_PATH,

    /** a property of an embedded value, written through it: {@code address.city} */
    EMBEDDED_PATH,

    /** a name that the entity does not have, and that does not start at one of its associations or embedded values */
    UNKNOWN
}
