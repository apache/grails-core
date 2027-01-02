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

import java.util.List;

import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;

import org.grails.datastore.gorm.query.criteria.DetachedAssociationCriteria;
import org.grails.datastore.mapping.query.Query;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;

/**
 * Converts the block of an association, as a detached criteria or a Hibernate query holds it.
 */
final class AssociationCriterionHandlers {

    private AssociationCriterionHandlers() {
    }

    static Predicate handleAssociationCriteria(
            CriterionContext context,
            DetachedAssociationCriteria<?> associationCriteria) {
        JpaQueryContext fromsByProvider = context.getQueryContext();
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        String associationName = associationCriteria.getAssociationPath();
        From<?, ?> associationRoot = fromsByProvider.resolveAssociation(associationName);

        // Create a nested context for this association
        JpaQueryContext nestedContext = new QueryAliasRegistrar(associationCriteria, null)
                .createContext(fromsByProvider, associationRoot, associationName);

        GrailsHibernatePersistentEntity associatedEntity = (GrailsHibernatePersistentEntity) associationCriteria.getAssociation().getAssociatedEntity();
        List<Query.Criterion> criteriaList = associationCriteria.getCriteria();
        if (criteriaList.isEmpty()) {
            return null;
        }
        Predicate block = criteriaBuilder.and(context.getPredicates(associationRoot, criteriaList, nestedContext, associatedEntity));
        // a block that names a left join is not covered by the setting: it does not require the association, as it does not
        // without the setting, also when a block beside it that names no join type does
        return associationCriteria.getRequestedJoinType() == JoinType.LEFT ? block :
                context.getOrBranchRequirements()
                        .require(fromsByProvider, associationName, associationRoot, associatedEntity, block);
    }

    static Predicate handleHibernateAssociationQuery(
            CriterionContext context,
            HibernateAssociationQuery associationQuery) {
        JpaQueryContext fromsByProvider = context.getQueryContext();
        HibernateCriteriaBuilder criteriaBuilder = context.getCriteriaBuilder();
        String associationName = associationQuery.associationPath;
        From<?, ?> associationRoot = fromsByProvider.resolveAssociation(associationName);

        // Create a nested context for this association
        JpaQueryContext nestedContext = JpaQueryContext.forBlock(fromsByProvider, null, associationRoot, associationName);

        GrailsHibernatePersistentEntity associatedEntity = associationQuery.getEntity();
        List<Query.Criterion> criteriaList = associationQuery.getAssociationCriteria();
        Predicate block = criteriaBuilder.and(context.getPredicates(associationRoot, criteriaList, nestedContext, associatedEntity));
        return criteriaList.isEmpty() ? block : context.getOrBranchRequirements()
                .require(fromsByProvider, associationName, associationRoot, associatedEntity, block);
    }
}
