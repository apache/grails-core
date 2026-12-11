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

import groovy.transform.CompileStatic
import org.hibernate.Session
import org.springframework.context.ApplicationEventPublisher

import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.event.PostQueryEvent
import org.grails.datastore.mapping.query.event.PreQueryEvent
import org.grails.orm.hibernate.GrailsHibernateTemplate
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity

/**
 * A PagedResultList for Hibernate 7.
 *
 * @since 8.0
 */
@CompileStatic
class HibernatePagedResultList extends grails.gorm.PagedResultList {

    private final GrailsHibernatePersistentEntity entity
    private final int max
    private final int offset
    // the count of the list of a static list, see countHqlOf
    private final String countHql
    // the template that counts the total of a criteria query, see getTotalCount
    private final transient GrailsHibernateTemplate template

    HibernatePagedResultList(HibernateQuery query) {
        super(query)
        this.entity = query.entity
        this.max = resolveMax(query)
        this.offset = resolveOffset(query)
        this.countHql = null
        this.template = null
    }

    HibernatePagedResultList(Query query) {
        super(query)
        this.entity = (GrailsHibernatePersistentEntity) query.entity
        this.max = resolveMax(query)
        this.offset = resolveOffset(query)
        this.countHql = countHqlOf(entity, query)
        this.template = null
    }

    HibernatePagedResultList(GrailsHibernateTemplate template, GrailsHibernatePersistentEntity entity, Query query) {
        super(query)
        this.entity = entity
        this.max = resolveMax(query)
        this.offset = resolveOffset(query)
        this.countHql = countHqlOf(entity, query)
        this.template = template
    }

    HibernatePagedResultList(GrailsHibernateTemplate template, PersistentEntity entity, Query query) {
        this(template, (GrailsHibernatePersistentEntity) entity, query)
    }

    private HibernatePagedResultList(GrailsHibernatePersistentEntity entity, int max, int offset, int totalCount, List resultList) {
        super(null)
        this.entity = entity
        this.max = max
        this.offset = offset
        this.@totalCount = totalCount
        this.@resultList = resultList
        this.countHql = null
        this.template = null
    }

    GrailsHibernatePersistentEntity getEntity() {
        return entity
    }

    @Override
    int getMax() {
        return max
    }

    @Override
    int getOffset() {
        return offset
    }

    @Override
    int getTotalCount() {
        if (this.@totalCount == Integer.MIN_VALUE) {
            Query query = getQuery()
            if (query == null) {
                this.@totalCount = 0
            } else if (query instanceof SelectHqlQuery) {
                SelectHqlQuery hqlQuery = (SelectHqlQuery) query
                // The listeners of a query prepare the session for it, as the one that enables the filter of a
                // multi-tenant entity does. The total can be read in another session than the list was, or
                // for another tenant, so the count announces itself as the list did.
                Datastore datastore = hqlQuery.session.datastore
                ApplicationEventPublisher publisher = datastore.applicationEventPublisher
                if (publisher != null) {
                    publisher.publishEvent(new PreQueryEvent(datastore, hqlQuery))
                }
                Object result = ((GrailsHibernateTemplate) hqlQuery.hibernateTemplate).execute({ Session session ->
                    session.createSelectionQuery(countHql, Long).singleResult
                })
                // a listener can replace the result of the count, as for the count of any other page
                if (publisher != null) {
                    PostQueryEvent postQueryEvent = new PostQueryEvent(datastore, hqlQuery, Collections.singletonList(result))
                    publisher.publishEvent(postQueryEvent)
                    List<?> results = postQueryEvent.results
                    result = results.isEmpty() ? null : results.get(0)
                }
                this.@totalCount = result == null ? 0 : ((Number) result).intValue()
            } else {
                Object clonedQuery = query.clone()
                if (!(clonedQuery instanceof Query)) {
                    this.@totalCount = 0
                } else {
                    Query newQuery = (Query) clonedQuery
                    newQuery.offset(0)
                    newQuery.max(-1)
                    newQuery.clearOrders()
                    newQuery.projections().count()
                    // in the template that the page was given, which flushes the session for the count as it does
                    // for the count of the HQL query of a static list
                    Number result = template != null ?
                            (Number) template.execute({ Session session -> newQuery.singleResult() }) : (Number) newQuery.singleResult()
                    this.@totalCount = result == null ? 0 : result.intValue()
                }
            }
        }
        return this.@totalCount
    }

    private Object writeReplace() throws ObjectStreamException {
        return new SerializationProxy(max, offset, getTotalCount(), this.@resultList)
    }

    /**
     * The count of a static list, which lists with HQL; cloning it as a criteria query loses its sort and fetch joins.
     * It is built with the list, from the same sort and fetch arguments, so a map of them that changes after the call
     * changes neither the list nor its total.
     */
    private static String countHqlOf(GrailsHibernatePersistentEntity entity, Query query) {
        return query instanceof SelectHqlQuery ?
                new HqlListQueryBuilder(entity, ((SelectHqlQuery) query).queryContext.settings().settings()).buildCountHql() : null
    }

    private static int resolveMax(Query query) {
        Integer queryMax = query == null ? null : query.max
        return queryMax != null ? queryMax : -1
    }

    private static int resolveOffset(Query query) {
        Integer queryOffset = query == null ? null : query.offset
        return queryOffset != null ? queryOffset : 0
    }

    private static final class SerializationProxy implements Serializable {

        private static final long serialVersionUID = 1L

        private final int max
        private final int offset
        private final int totalCount
        private final List resultList

        private SerializationProxy(int max, int offset, int totalCount, List resultList) {
            this.max = max
            this.offset = offset
            this.totalCount = totalCount
            this.resultList = resultList
        }

        private Object readResolve() {
            return new HibernatePagedResultList(null, max, offset, totalCount, resultList)
        }

    }

}
