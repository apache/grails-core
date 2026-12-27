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

import jakarta.persistence.criteria.Join
import jakarta.persistence.criteria.JoinType
import jakarta.persistence.criteria.Path
import jakarta.persistence.criteria.Predicate

import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.query.Query
import org.hibernate.query.criteria.HibernateCriteriaBuilder
import org.hibernate.query.criteria.JpaPredicate
import spock.lang.Specification

class OrBranchRequirementsSpec extends Specification {

    HibernateCriteriaBuilder builder = Mock()
    OrBranchRequirements requirements = new OrBranchRequirements(builder)

    Predicate block = Mock()
    Join join = Mock() {
        getJoinType() >> JoinType.LEFT
        get('id') >> Mock(Path)
    }
    JpaQueryContext context = Mock() {
        isLeftForAlternatives('club') >> true
    }
    PersistentEntity club = Mock() {
        getIdentity() >> Mock(PersistentProperty) { getName() >> 'id' }
    }

    private Query.Disjunction or(int branches) {
        Query.Disjunction junction = new Query.Disjunction()
        branches.times { junction.add(new Query.IsNull('name')) }
        junction
    }

    void 'an association is required only inside an or with more than one branch: #branches'() {
        given:
        JpaPredicate exists = Mock()
        JpaPredicate both = Mock()
        Predicate result = null

        when:
        requirements.inJunction(or(branches)) {
            result = requirements.require(context, 'club', join, club, block)
        }

        then:
        calls * builder.isNotNull(_) >> exists
        calls * builder.and(exists, block) >> both
        result == (calls ? both : block)

        where:
        branches || calls
        1        || 0
        2        || 1
    }

    void 'below a not inside an or, the requirement goes outside the not'() {
        given:
        JpaPredicate exists = Mock()
        JpaPredicate wrapped = Mock()
        Predicate negation = Mock()
        Predicate inside = null
        Predicate outside = null

        when:
        requirements.inJunction(or(2)) {
            outside = requirements.inJunction(new Query.Negation()) {
                inside = requirements.require(context, 'club', join, club, block)
                negation
            }
        }

        then:
        1 * builder.isNotNull(_) >> exists
        1 * builder.and({ Object[] required -> required as List == [exists, negation] }) >> wrapped
        inside == block
        outside == wrapped
    }

    void 'a failed conversion leaves no or behind'() {
        when:
        requirements.inJunction(or(2)) { throw new IllegalStateException('failed') }

        then:
        thrown(IllegalStateException)

        when:
        Predicate result = requirements.require(context, 'club', join, club, block)

        then:
        0 * builder._
        result == block
    }
}
