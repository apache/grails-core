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
package org.apache.grails.data.hibernate7.core.json

import java.lang.reflect.Type

import groovy.transform.CompileStatic

import org.hibernate.type.descriptor.java.spi.JsonJavaType
import org.hibernate.type.spi.TypeConfiguration

/**
 * The Java type of a property GORM stores as JSON. Hibernate compares the value of such a property with
 * the copy it took when the entity was loaded, to find out whether to update it. A class without an
 * {@code equals} of its own, as most classes held in a JSON document are, would never equal its copy, and
 * the entity would be updated by every flush; two values are therefore also equal when they are written
 * as the same JSON document.
 *
 * @since 10.0.0
 */
@CompileStatic
class GrailsJsonJavaType<T> extends JsonJavaType<T> {

    GrailsJsonJavaType(Type type, TypeConfiguration typeConfiguration) {
        super(type, null, typeConfiguration)
    }

    @Override
    boolean areEqual(T one, T another) {
        if (one.is(another)) {
            return true
        }
        if (one == null || another == null) {
            return false
        }
        one.equals(another) || toString(one) == toString(another)
    }
}
