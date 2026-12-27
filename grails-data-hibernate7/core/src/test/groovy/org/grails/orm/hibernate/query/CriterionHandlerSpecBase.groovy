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
package org.grails.orm.hibernate.query

import jakarta.persistence.criteria.CriteriaQuery
import jakarta.persistence.criteria.Predicate
import jakarta.persistence.criteria.Root

import grails.gorm.annotation.Entity
import grails.gorm.tests.HibernateGormDatastoreSpec
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity

/**
 * Runs one handler on its own and returns the names of the rows that its predicate matches.
 */
abstract class CriterionHandlerSpecBase extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(HandlerSpecItem, HandlerSpecOwner)
    }

    void setup() {
        HandlerSpecOwner ann = new HandlerSpecOwner(name: 'ann').save(failOnError: true)
        new HandlerSpecItem(name: 'apple', label: 'apple', qty: 2, owner: ann).addToTags('red').save(failOnError: true)
        new HandlerSpecItem(name: 'Banana', label: 'yellow', qty: 3).save(failOnError: true)
        new HandlerSpecItem(name: 'none').save(flush: true, failOnError: true)
    }

    protected GrailsHibernatePersistentEntity getItemEntity() {
        session.datastore.mappingContext.getPersistentEntity(HandlerSpecItem.name) as GrailsHibernatePersistentEntity
    }

    protected PredicateGenerator getGenerator() {
        new PredicateGenerator(sessionFactory.criteriaBuilder, session.datastore.mappingContext.conversionService)
    }

    protected CriterionContext context(CriteriaQuery<?> query, Root<?> root, boolean asStatement = false) {
        new CriterionContext(query, root, new JpaQueryContext(root), itemEntity, generator, sessionFactory.criteriaBuilder,
                session.datastore.mappingContext.conversionService, asStatement)
    }

    protected List<String> names(boolean asStatement = false, Closure<Predicate> predicate) {
        CriteriaQuery<String> query = sessionFactory.criteriaBuilder.createQuery(String)
        Root<HandlerSpecItem> root = query.from(HandlerSpecItem)
        Predicate where = predicate.call(context(query, root, asStatement))
        query.select(root.<String>get('name')).where(where)
        sessionFactory.currentSession.createQuery(query).resultList.sort()
    }
}

@Entity
class HandlerSpecItem {
    String name
    String label
    Integer qty
    HandlerSpecOwner owner
    static hasMany = [tags: String]

    static constraints = {
        label nullable: true
        qty nullable: true
        owner nullable: true
    }
}

@Entity
class HandlerSpecOwner {
    String name
}
