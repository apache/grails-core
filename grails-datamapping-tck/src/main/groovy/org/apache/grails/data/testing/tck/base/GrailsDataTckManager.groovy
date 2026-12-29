/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.grails.data.testing.tck.base

import spock.lang.Specification

import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.Session

abstract class GrailsDataTckManager {

    static final CURRENT_TEST_NAME = 'current.gorm.test'

    Session session

    abstract Session createSession()

    private Set<Class> domainClasses = []

    /**
     * Returns a defensive copy of the registered domain classes.
     * Mutating this array will not affect the manager state.
     */
    Class[] getDomainClasses() {
        domainClasses as Class[]
    }

    @Deprecated
    void addAllDomainClasses(Collection<Class> classes) {
        if (classes) {
            registerDomainClasses(classes as Class[])
        }
    }

    /**
     * Adds all the specified classes to the domain classes list.
     * @param classes The classes to add
     */
    void registerDomainClasses(Class... classes) {
        if (classes) {
            domainClasses.addAll(classes)
        }
    }

    void setupSpec() {
        // noop
    }

    void cleanupSpec() {
        // noop
    }

    void cleanRegistry() {
        for (Class domainClass : domainClasses) {
            GroovySystem.metaClassRegistry.removeMetaClass(domainClass)
        }
    }

    void setup(Class<? extends Specification> spec) {
        System.setProperty(CURRENT_TEST_NAME, spec.getClass().simpleName - 'Spec')
        session = createSession()
        DatastoreUtils.bindSession(session)
    }

    void cleanup() {
        System.clearProperty(CURRENT_TEST_NAME)

        try {
            if (session) {
                session.disconnect()
                DatastoreUtils.unbindSession(session)
            }
        }
        catch (ignored) {

        }

        try {
            destroy()
        }
        catch (ignored) {

        }

        cleanRegistry()
    }

    void destroy() {
        // noop
    }

    boolean supportsMultipleDataSources() {
        false
    }

    /**
     * Whether a "not equal" comparison matches the rows that have no value for the property.
     * The answer is a native property of the store, because nothing in the documentation defines
     * {@code !=} for a null: a SQL database leaves those rows out, MongoDB returns them.
     */
    boolean notEqualMatchesNullRows() {
        true
    }

    /**
     * Whether the store runs queries that join associations: a restriction through a nested association
     * path and explicit left joins. MongoDB rejects join queries and the simple in-memory datastore has no
     * join support, so a store has to say that it supports them for those specs to run.
     */
    boolean supportsJoinQueries() {
        false
    }

    void setupMultiDataSource(Class... domainClasses) {
        // noop - override in implementations that support multiple datasources
    }

    void cleanupMultiDataSource() {
        // noop - override in implementations that support multiple datasources
    }

    def getServiceForConnection(Class serviceType, String connectionName) {
        null
    }

    boolean supportsMultiTenantMultiDataSource() {
        false
    }

    void setupMultiTenantMultiDataSource(Class... domainClasses) {
        // noop - override in implementations that support DISCRIMINATOR multi-tenancy + multiple datasources
    }

    void cleanupMultiTenantMultiDataSource() {
        // noop - override in implementations that support DISCRIMINATOR multi-tenancy + multiple datasources
    }

    def getServiceForMultiTenantConnection(Class serviceType, String connectionName) {
        null
    }
}
