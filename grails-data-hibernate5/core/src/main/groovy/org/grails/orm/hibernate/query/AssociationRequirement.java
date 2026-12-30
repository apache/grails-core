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

import java.util.Map;

import jakarta.persistence.criteria.JoinType;

import org.hibernate.Criteria;
import org.hibernate.criterion.CriteriaQuery;
import org.hibernate.criterion.Criterion;
import org.hibernate.criterion.Restrictions;
import org.hibernate.engine.spi.TypedValue;

/**
 * Requires the associated entity of a left join that an association block in an "or" made, as the inner join of such a
 * block would. A query that requests a left join of the association keeps the entities without it, so nothing is
 * required then. The query can request it after the block, so this is decided once the criteria are built.
 */
final class AssociationRequirement implements Criterion {

    private static final long serialVersionUID = 1L;

    private final String associationPath;
    private final Criterion associated;
    private boolean waived;

    /**
     * @param associationPath The path of the association from the queried class
     * @param alias The alias of the join
     * @param identifier The name of the identifier property of the associated class, which an ordinary property named
     * {@code id} must not stand in for
     */
    AssociationRequirement(String associationPath, String alias, String identifier) {
        this.associationPath = associationPath;
        this.associated = Restrictions.isNotNull(alias + "." + identifier);
    }

    /**
     * Requires nothing when one of the requests for the association is a left join.
     *
     * @param requests The join types that the query requests, by association path
     */
    void apply(Map<String, JoinType> requests) {
        if (requests.get(associationPath) == JoinType.LEFT) {
            waived = true;
        }
    }

    @Override
    public String toSqlString(Criteria criteria, CriteriaQuery criteriaQuery) {
        return waived ? "1=1" : associated.toSqlString(criteria, criteriaQuery);
    }

    @Override
    public TypedValue[] getTypedValues(Criteria criteria, CriteriaQuery criteriaQuery) {
        return waived ? new TypedValue[0] : associated.getTypedValues(criteria, criteriaQuery);
    }

    @Override
    public String toString() {
        return associated.toString();
    }
}
