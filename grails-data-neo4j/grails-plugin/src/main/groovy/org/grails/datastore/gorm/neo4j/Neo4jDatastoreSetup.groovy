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
package org.grails.datastore.gorm.neo4j

import groovy.transform.CompileStatic

import org.springframework.core.env.PropertyResolver

import grails.neo4j.Neo4jEntity
import org.grails.datastore.mapping.model.config.GormProperties
import org.grails.datastore.mapping.reflect.ClassPropertyFetcher

/**
 * What {@link Neo4jDatastoreConfiguration} builds the datastore from: the configuration, the classes it maps, and
 * whether it is secondary to GORM for Hibernate.
 *
 * <p>A datastore secondary to GORM for Hibernate maps only the classes that are Neo4j entities or are mapped with
 * {@code neo4j}, names its data services after {@code neo4j}, and leaves {@code grailsDomainClassMappingContext} to
 * GORM for Hibernate.</p>
 *
 * <p>A context that is not a Grails application registers one as a singleton under {@link #BEAN_NAME} before the
 * configuration is read. In a Grails application the configuration builds one from the {@code grailsApplication}, and
 * the datastore is secondary when a Hibernate plugin is loaded.</p>
 *
 * @since 10.0
 */
@CompileStatic
class Neo4jDatastoreSetup {

    static final String BEAN_NAME = 'neo4jDatastoreSetup'

    /** The name of the mapping strategy of the classes a secondary datastore maps. */
    static final String DATASTORE_TYPE = 'neo4j'

    /** The configuration of the datastore. */
    final PropertyResolver configuration

    /** The classes the datastore maps. */
    final Class[] persistentClasses

    /** Whether the datastore is secondary to GORM for Hibernate. */
    final boolean secondary

    Neo4jDatastoreSetup(PropertyResolver configuration, Collection<Class> persistentClasses, boolean secondary) {
        this.configuration = configuration
        this.persistentClasses = (persistentClasses ?: []) as Class[]
        this.secondary = secondary
    }

    /**
     * The setup of a datastore that maps the given classes, or, when it is secondary, those of them that are Neo4j
     * entities or are mapped with {@code neo4j}.
     *
     * @param configuration the configuration of the datastore
     * @param classes the domain classes
     * @param secondary whether the datastore is secondary to GORM for Hibernate
     * @return the setup
     */
    static Neo4jDatastoreSetup of(PropertyResolver configuration, Collection<Class> classes, boolean secondary) {
        Collection<Class> mapped = secondary ? classes.findAll { Class cls -> isMappedClass(cls) } : classes
        new Neo4jDatastoreSetup(configuration, mapped, secondary)
    }

    /** Whether a datastore secondary to GORM for Hibernate maps the class. */
    static boolean isMappedClass(Class cls) {
        Neo4jEntity.isAssignableFrom(cls) || DATASTORE_TYPE == ClassPropertyFetcher.getStaticPropertyValue(cls, GormProperties.MAPPING_STRATEGY, String)
    }
}
