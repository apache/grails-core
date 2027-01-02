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

package org.grails.datastore.gorm.query.criteria

import jakarta.persistence.criteria.JoinType

import groovy.transform.Internal

import grails.gorm.DetachedCriteria
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.query.Query.Criterion
import org.grails.datastore.mapping.query.api.AssociationCriteria

/**
 * Criterion related to an association
 *
 * @author Graeme Rocher
 * @since 1.0
 */
class DetachedAssociationCriteria<T> extends DetachedCriteria<T> implements Criterion, AssociationCriteria {

    final Association association
    final String associationPath

    /**
     * The join type given to the block, as in {@code club(1) { }}, or {@code null} when it names none. Unlike
     * {@code join(String, JoinType)} it belongs to this block alone and asks for no fetch. It is set by the criteria
     * DSL and read by the datastore; an application does not set it.
     *
     * @since 8.0.3
     */
    @Internal
    JoinType requestedJoinType

    DetachedAssociationCriteria(Class<T> targetClass, Association association) {
        this(targetClass, association, null)
    }

    DetachedAssociationCriteria(Class targetClass, Association association, String alias) {
        super(targetClass, alias)
        this.association = association
        this.associationPath = association.getName()
    }

    DetachedAssociationCriteria(Class targetClass, Association association, String associationPath, String alias) {
        super(targetClass, alias)
        this.association = association
        this.associationPath = associationPath
    }
}
