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
package org.grails.orm.hibernate.cfg.domainbinding.secondpass

import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import org.hibernate.Length
import org.hibernate.mapping.Column

/**
 * What the column of the elements of a collection takes from the mapped type of the property: an unbounded column for the
 * type {@code text}. The {@code maxSize} of a collection bounds its number of elements, and its {@code inList} lists whole
 * collections, so neither is the length of an element.
 */
@CompileStatic
@PackageScope
final class TextElementColumn {

    private TextElementColumn() {
    }

    /** Leaves the column unbounded for a mapped type of {@code text}, and does nothing for any other type. */
    @PackageScope
    static void bind(Column column, String typeName) {
        if ('text'.equalsIgnoreCase(typeName)) {
            column.length = Length.LONG32
        }
    }
}
