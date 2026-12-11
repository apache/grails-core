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
package org.grails.datastore.mapping.query.api;

import java.util.List;

import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.query.Query;

/**
 * Interface for criteria related to an association
 *
 * @author Graeme Rocher
 * @since 1.0
 */
public interface AssociationCriteria {

    @SuppressWarnings("rawtypes")
    Association getAssociation();

    List<Query.Criterion> getCriteria();

    /**
     * @return The path of the association from the entity the criteria are added to, which has more than one name
     * only for an alias of a path through several associations
     * @since 8.0.1
     */
    default String getAssociationPath() {
        return getAssociation().getName();
    }
}
