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

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import spock.lang.Specification

/**
 * What {@code createAlias} hands a datastore when an association path is declared under several aliases. The
 * mapping context decides: one that implements {@link MultipleAliasesMappingContext} and says it joins a path once
 * for each alias gets every alias, one that does not keeps the latest alias of a path, as it always has.
 */
class DetachedCriteriaMultipleAliasesSpec extends Specification {

    private static class AliasKeepingContext extends KeyValueMappingContext implements MultipleAliasesMappingContext {

        AliasKeepingContext() {
            super('test')
        }

        @Override
        boolean isMultipleAliasesPerAssociationSupported() {
            true
        }
    }

    private static class ContextCriteria extends DetachedCriteria<MaParent> {

        ContextCriteria(PersistentEntity entity) {
            super(MaParent)
            persistentEntity = entity
        }

        @Override
        protected initialiseIfNecessary(Class<MaParent> targetClass) {
        }
    }

    private static ContextCriteria criteriaOn(KeyValueMappingContext context) {
        context.addPersistentEntities(MaParent, MaChild, MaRelated, MaOwner)
        new ContextCriteria(context.getPersistentEntity(MaParent.name))
    }

    private static List<List> declared(DetachedCriteria criteria) {
        criteria.criteria.findAll { it instanceof DetachedAssociationCriteria }.collect {
            DetachedAssociationCriteria c = (DetachedAssociationCriteria) it
            [c.associationPath, c.alias, c.pathFromAlias]
        }
    }

    void "a datastore that opts in gets each alias of a path once, however often it is declared"() {
        given:
        ContextCriteria criteria = criteriaOn(new AliasKeepingContext())

        when:
        criteria.createAlias('children', 'c1')
        criteria.createAlias('children', 'c2')
        criteria.createAlias('children', 'c2')

        then:
        declared(criteria) == [['children', 'c1', null], ['children', 'c2', null]]
    }

    void "declaring the first alias again is still one alias"() {
        given:
        ContextCriteria criteria = criteriaOn(new AliasKeepingContext())

        when:
        criteria.createAlias('children', 'c1')
        criteria.createAlias('children', 'c1')

        then:
        declared(criteria) == [['children', 'c1', null]]
    }

    void "a path that starts at a later alias keeps that alias, and so does the next hop from the alias it declares"() {
        given:
        ContextCriteria criteria = criteriaOn(new AliasKeepingContext())

        when:
        criteria.createAlias('children', 'c1')
        criteria.createAlias('children', 'c2')
        criteria.createAlias('c2.related', 'r')
        criteria.createAlias('c2.related', 'r')
        criteria.createAlias('r.owner', 'o')
        criteria.createAlias('r.owner', 'o')

        then:
        declared(criteria) == [
                ['children', 'c1', null],
                ['children', 'c2', null],
                ['children.related', 'r', 'c2.related'],
                ['children.related.owner', 'o', 'r.owner']
        ]
    }

    void "a second-level path declared from the first alias and from a later one keeps each alias once, and only the later one names its origin"() {
        given:
        ContextCriteria criteria = criteriaOn(new AliasKeepingContext())

        when:
        criteria.createAlias('children', 'c1')
        criteria.createAlias('children', 'c2')
        criteria.createAlias('c2.related', 'r2')
        criteria.createAlias('c1.related', 'r1')
        criteria.createAlias('c1.related', 'r1')
        criteria.createAlias('c1.related', 'r1b')
        criteria.createAlias('c1.related', 'r1b')

        then:
        declared(criteria) == [
                ['children', 'c1', null],
                ['children', 'c2', null],
                ['children.related', 'r2', 'c2.related'],
                ['children.related', 'r1', null],
                ['children.related', 'r1b', null]
        ]
    }

    void "a datastore that does not opt in keeps the latest alias of a path, as it always has"() {
        given:
        ContextCriteria criteria = criteriaOn(new KeyValueMappingContext('test'))

        when:
        criteria.createAlias('children', 'c1')
        criteria.createAlias('children', 'c2')
        criteria.createAlias('children', 'c2')

        then:
        declared(criteria) == [['children', 'c2', null]]
    }
}

@Entity
class MaParent {
    String name
    Set<MaChild> children
    static hasMany = [children: MaChild]
}

@Entity
class MaChild {
    String name
    MaRelated related
}

@Entity
class MaRelated {
    String name
    MaOwner owner
}

@Entity
class MaOwner {
    String name
}
