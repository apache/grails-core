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
package org.grails.orm.hibernate.query;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import org.grails.datastore.mapping.query.Query;

/**
 * The restrictions of one block over a collection of basic values, as {@code tags { eq('elements', 'a'); eq('elements', 'b') }}:
 * every restriction is a test of the same element, so an element has to satisfy all of them. The values of the first
 * restriction are the values of this criterion, and the others are compared with them by the database, which keeps the
 * collation of the column: two strings that it takes for equal are one value, as they are in a plain restriction.
 */
public final class ElementsInAll extends Query.In {

    private final List<List<Object>> restrictions;

    /**
     * @param collection the name of the collection of basic values
     * @param restrictions the values that each restriction of the block accepts, two or more
     */
    public ElementsInAll(String collection, List<? extends Collection<?>> restrictions) {
        super(collection, new ArrayList<Object>(restrictions.get(0)));
        List<List<Object>> copy = new ArrayList<>();
        for (Collection<?> values : restrictions) {
            copy.add(new ArrayList<Object>(values));
        }
        this.restrictions = Collections.unmodifiableList(copy);
    }

    /**
     * @return the values that each restriction of the block accepts, the first one first
     */
    public List<List<Object>> getRestrictions() {
        return restrictions;
    }
}
