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

package org.grails.datastore.gorm.multitenancy

import groovy.transform.CompileStatic
import groovy.transform.stc.ClosureParams
import groovy.transform.stc.SimpleType

import org.springframework.transaction.TransactionDefinition

import grails.gorm.DetachedCriteria
import grails.gorm.api.GormAllOperations
import grails.gorm.multitenancy.Tenants
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.finders.FinderMethod
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.multitenancy.MultiTenantCapableDatastore
import org.grails.datastore.mapping.query.api.BuildableCriteria
import org.grails.datastore.mapping.query.api.Criteria

/**
 * Wraps each method call in the the given tenant id.
 *
 * Not currently constructed by any code path in this codebase: {@code GormStaticApi.withTenant
 * (Serializable)} resolves a tenant-qualified API via {@code forQualifier(...)} instead of
 * wrapping one in this decorator. Kept for source/binary compatibility with anything outside this
 * repository that constructs it directly.
 *
 * @author Graeme Rocher
 * @since 6.0
 */
@CompileStatic
class TenantDelegatingGormOperations<D> implements GormAllOperations<D> {

    final Datastore datastore
    final Serializable tenantId
    final GormAllOperations<D> allOperations

    TenantDelegatingGormOperations(Datastore datastore, Serializable tenantId, GormAllOperations<D> allOperations) {
        this.datastore = datastore
        this.tenantId = tenantId
        this.allOperations = allOperations
    }

    /**
     * Resolves the already-held datastore instance directly, rather than looking it back up by
     * class through {@code Tenants.withId(Class, ...)} — that overload now resolves by domain
     * class, not datastore class, and this datastore instance is already in hand.
     */
    private MultiTenantCapableDatastore requireMultiTenantCapableDatastore() {
        if (datastore instanceof MultiTenantCapableDatastore) {
            return (MultiTenantCapableDatastore) datastore
        }
        throw new UnsupportedOperationException('Datastore implementation does not support multi-tenancy')
    }

    @Override
    def propertyMissing(D instance, String name) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.propertyMissing(instance, name)
        }
    }

    @Override
    boolean instanceOf(D instance, Class cls) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.instanceOf(instance, cls)
        }
    }

    @Override
    D lock(D instance) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.lock(instance)
        }
    }

    @Override
    def <T> T mutex(D instance, Closure<T> callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.mutex(instance, callable)
        }
    }

    @Override
    D refresh(D instance) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.refresh(instance)
        }
    }

    @Override
    boolean supportsLockedRefresh() {
        allOperations.supportsLockedRefresh()
    }

    @Override
    D refresh(D instance, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.refresh(instance, args)
        }
    }

    @Override
    D save(D instance) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.save(instance)
        }
    }

    @Override
    D insert(D instance) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.insert(instance)
        }
    }

    @Override
    D insert(D instance, Map params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.insert(instance, params)
        }
    }

    @Override
    D merge(D instance, Map params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.merge(instance, params)
        }
    }

    @Override
    D save(D instance, boolean validate) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.save(instance, validate)
        }
    }

    @Override
    D save(D instance, Map params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.save(instance, params)
        }
    }

    @Override
    Serializable ident(D instance) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.ident(instance)
        }
    }

    @Override
    D attach(D instance) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.attach(instance)
        }
    }

    @Override
    boolean isAttached(D instance) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.isAttached(instance)
        }
    }

    @Override
    void discard(D instance) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.discard(instance)
        }
    }

    @Override
    void delete(D instance) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.delete(instance)
        }
    }

    @Override
    void delete(D instance, Map params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.delete(instance, params)
        }
    }

    @Override
    PersistentEntity getGormPersistentEntity() {
        allOperations.gormPersistentEntity
    }

    @Override
    List<FinderMethod> getGormDynamicFinders() {
        return allOperations.gormDynamicFinders
    }

    @Override
    AutoTimestampEventListener getAutoTimestampEventListener() {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.autoTimestampEventListener
        }
    }

    @Override
    DetachedCriteria<D> where(Closure callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.where(callable)
        }
    }

    @Override
    DetachedCriteria<D> whereLazy(Closure callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.whereLazy(callable)
        }
    }

    @Override
    DetachedCriteria<D> whereAny(Closure callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.whereAny(callable)
        }
    }

    @Override
    List<D> findAll(Closure callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAll(callable)
        }
    }

    @Override
    List<D> findAll(Map args, Closure callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAll(args, callable)
        }
    }

    @Override
    D find(Closure callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.find(callable)
        }
    }

    @Override
    List<Serializable> saveAll(Object... objectsToSave) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.saveAll(objectsToSave)
        }
    }

    @Override
    List<Serializable> saveAll(Iterable<?> objectsToSave) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.saveAll(objectsToSave)
        }
    }

    @Override
    Number deleteAll() {
        (Number) Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.deleteAll()
        }
    }

    @Override
    Number deleteAll(Map params) {
        (Number) Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.deleteAll(params)
        }
    }

    @Override
    void deleteAll(Object... objectsToDelete) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.deleteAll(objectsToDelete)
        }
    }

    @Override
    void deleteAll(Map params, Object... objectsToDelete) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.deleteAll(params, objectsToDelete)
        }
    }

    @Override
    void deleteAll(Iterable objectsToDelete) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.deleteAll(objectsToDelete)
        }
    }

    @Override
    void deleteAll(Map params, Iterable objectsToDelete) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.deleteAll(params, objectsToDelete)
        }
    }

    @Override
    D create() {
        allOperations.create()
    }

    @Override
    D get(Serializable id) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.get(id)
        }
    }

    @Override
    D read(Serializable id) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.read(id)
        }
    }

    @Override
    D load(Serializable id) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.load(id)
        }
    }

    @Override
    D proxy(Serializable id) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.proxy(id)
        }
    }

    @Override
    List<D> getAll(Iterable<Serializable> ids) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.getAll(ids)
        }
    }

    @Override
    List<D> getAll(Serializable... ids) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.getAll(ids)
        }
    }

    @Override
    List<D> getAll() {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.getAll()
        }
    }

    @Override
    BuildableCriteria createCriteria() {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.createCriteria()
        }
    }

    @Override
    def <T> T withCriteria(@DelegatesTo(Criteria) Closure<T> callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.withCriteria(callable)
        }
    }

    @Override
    def <T> T withCriteria(Map builderArgs, @DelegatesTo(Criteria) Closure callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.withCriteria(builderArgs, callable)
        }
    }

    @Override
    D lock(Serializable id) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.lock(id)
        }
    }

    @Override
    D lock(Map args, Serializable id) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.lock(args, id)
        }
    }

    @Override
    D merge(D d) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.merge(d)
        }
    }

    @Override
    Long count() {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.count()
        }
    }

    @Override
    Long getCount() {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.getCount()
        }
    }

    @Override
    boolean exists(Serializable id) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.exists(id)
        }
    }

    @Override
    List<D> list(Map params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.list(params)
        }
    }

    @Override
    List<D> list() {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.list()
        }
    }

    @Override
    List<D> findAll(Map params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAll(params)
        }
    }

    @Override
    List<D> findAll() {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAll()
        }
    }

    @Override
    List<D> findAll(D example) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAll(example)
        }
    }

    @Override
    List<D> findAll(D example, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAll(example, args)
        }
    }

    @Override
    D first() {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.first()
        }
    }

    @Override
    D first(String propertyName) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.first(propertyName)
        }
    }

    @Override
    D first(Map queryParams) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.first(queryParams)
        }
    }

    @Override
    D last() {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.last()
        }
    }

    @Override
    D last(String propertyName) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.last(propertyName)
        }
    }

    @Override
    Object methodMissing(String methodName, Object arg) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.methodMissing(methodName, arg)
        }
    }

    @Override
    Object propertyMissing(String property) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.propertyMissing(property)
        }
    }

    @Override
    void propertyMissing(String property, Object value) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.propertyMissing(property, value)
        }
    }

    @Override
    D last(Map queryParams) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.last(queryParams)
        }
    }

    @Override
    List<D> findAllWhere(Map queryMap) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAllWhere(queryMap)
        }
    }

    @Override
    List<D> findAllWhere(Map queryMap, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAllWhere(queryMap, args)
        }
    }

    @Override
    D find(D example) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.find(example)
        }
    }

    @Override
    D find(D example, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.find(example, args)
        }
    }

    @Override
    D findWhere(Map queryMap) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findWhere(queryMap)
        }
    }

    @Override
    D findWhere(Map queryMap, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findWhere(queryMap, args)
        }
    }

    @Override
    D findOrCreateWhere(Map queryMap) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findOrCreateWhere(queryMap)
        }
    }

    @Override
    D findOrSaveWhere(Map queryMap) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findOrSaveWhere(queryMap)
        }
    }

    @Override
    def <T> T withSession(Closure<T> callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.withSession(callable)
        }
    }

    @Override
    def <T> T withDatastoreSession(@ClosureParams(value = SimpleType, options = 'org.grails.datastore.mapping.core.Session') Closure<T> callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.withDatastoreSession(callable)
        }
    }

    @Override
    def <T> T withTransaction(@ClosureParams(value = SimpleType, options = 'org.springframework.transaction.TransactionStatus') Closure<T> callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.withTransaction(callable)
        }
    }

    @Override
    def <T> T withNewTransaction(@ClosureParams(value = SimpleType, options = 'org.springframework.transaction.TransactionStatus') Closure<T> callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.withNewTransaction(callable)
        }
    }

    @Override
    def <T> T withTransaction(Map transactionProperties, @ClosureParams(value = SimpleType, options = 'org.springframework.transaction.TransactionStatus') Closure<T> callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.withTransaction(transactionProperties, callable)
        }
    }

    @Override
    def <T> T withNewTransaction(Map transactionProperties, @ClosureParams(value = SimpleType, options = 'org.springframework.transaction.TransactionStatus') Closure<T> callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.withNewTransaction(transactionProperties, callable)
        }
    }

    @Override
    def <T> T withTransaction(TransactionDefinition definition, @ClosureParams(value = SimpleType, options = 'org.springframework.transaction.TransactionStatus') Closure<T> callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.withTransaction(definition, callable)
        }
    }

    @Override
    def <T> T withNewSession(Closure<T> callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.withNewSession(callable)
        }
    }

    @Override
    def <T> T withStatelessSession(Closure<T> callable) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.withStatelessSession(callable)
        }
    }

    @Override
    List executeQuery(CharSequence query) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.executeQuery(query)
        }
    }

    @Override
    List executeQuery(CharSequence query, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.executeQuery(query, args)
        }
    }

    @Override
    List executeQuery(CharSequence query, Map params, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.executeQuery(query, params, args)
        }
    }

    @Override
    List executeQuery(CharSequence query, Collection params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.executeQuery(query, params)
        }
    }

    @Override
    List executeQuery(CharSequence query, Object... params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.executeQuery(query, params)
        }
    }

    @Override
    List executeQuery(CharSequence query, Collection params, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.executeQuery(query, params, args)
        }
    }

    @Override
    Integer executeUpdate(CharSequence query) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.executeUpdate(query)
        }
    }

    @Override
    Integer executeUpdate(CharSequence query, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.executeUpdate(query, args)
        }
    }

    @Override
    Integer executeUpdate(CharSequence query, Map params, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.executeUpdate(query, params, args)
        }
    }

    @Override
    Integer executeUpdate(CharSequence query, Collection params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.executeUpdate(query, params)
        }
    }

    @Override
    Integer executeUpdate(CharSequence query, Object... params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.executeUpdate(query, params)
        }
    }

    @Override
    Integer executeUpdate(CharSequence query, Collection params, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.executeUpdate(query, params, args)
        }
    }

    @Override
    D find(CharSequence query) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.find(query)
        }
    }

    @Override
    D find(CharSequence query, Map params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.find(query, params)
        }
    }

    @Override
    D find(CharSequence query, Map params, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.find(query, params, args)
        }
    }

    @Override
    D find(CharSequence query, Collection params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.find(query, params)
        }
    }

    @Override
    D find(CharSequence query, Object[] params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.find(query, params)
        }
    }

    @Override
    D find(CharSequence query, Collection params, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.find(query, params, args)
        }
    }

    @Override
    List<D> findAll(CharSequence query) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAll(query)
        }
    }

    @Override
    List<D> findAll(CharSequence query, Map params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAll(query, params)
        }
    }

    @Override
    List<D> findAll(CharSequence query, Map params, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAll(query, params, args)
        }
    }

    @Override
    List<D> findAll(CharSequence query, Collection params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAll(query, params)
        }
    }

    @Override
    List<D> findAll(CharSequence query, Object[] params) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAll(query, params)
        }
    }

    @Override
    List<D> findAll(CharSequence query, Collection params, Map args) {
        Tenants.withId(requireMultiTenantCapableDatastore(), tenantId) {
            allOperations.findAll(query, params, args)
        }
    }

    @Override
    def <T> T withTenant(Serializable tenantId, Closure<T> callable) {
        allOperations.withTenant(tenantId, callable)
    }

    @Override
    GormAllOperations<D> eachTenant(Closure callable) {
        allOperations.eachTenant(callable)
    }

    @Override
    GormAllOperations<D> withTenant(Serializable tenantId) {
        allOperations.withTenant(tenantId)
    }
}
