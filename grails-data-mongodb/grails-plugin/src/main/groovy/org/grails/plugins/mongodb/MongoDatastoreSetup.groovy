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
package org.grails.plugins.mongodb

import groovy.transform.CompileStatic

import org.springframework.core.env.PropertyResolver

import grails.mongodb.MongoEntity
import org.grails.datastore.mapping.model.config.GormProperties
import org.grails.datastore.mapping.reflect.ClassPropertyFetcher

/**
 * What {@link MongoDatastoreConfiguration} builds the datastore from: the configuration, the classes it maps, and
 * whether it is secondary to GORM for Hibernate.
 *
 * <p>A datastore secondary to GORM for Hibernate maps only the classes that are MongoDB entities or are mapped with
 * {@code mongo}, names its data services after {@code mongo}, and leaves {@code grailsDomainClassMappingContext} to
 * GORM for Hibernate.</p>
 *
 * <p>The configuration builds one from the {@code grailsApplication} of a Grails application, and the datastore is
 * secondary when a Hibernate plugin is loaded.</p>
 *
 * @since 10.0
 */
@CompileStatic
class MongoDatastoreSetup {

    static final String BEAN_NAME = 'mongoDatastoreSetup'

    /** The name of the mapping strategy of the classes a secondary datastore maps. */
    static final String DATASTORE_TYPE = 'mongo'

    /** The configuration of the datastore. */
    final PropertyResolver configuration

    /** The classes the datastore maps. */
    final Class[] persistentClasses

    /** Whether the datastore is secondary to GORM for Hibernate. */
    final boolean secondary

    MongoDatastoreSetup(PropertyResolver configuration, Collection<Class> persistentClasses, boolean secondary) {
        this.configuration = configuration
        this.persistentClasses = (persistentClasses ?: []) as Class[]
        this.secondary = secondary
    }

    /**
     * The setup of a datastore that maps the given classes, or, when it is secondary, those of them that are MongoDB
     * entities or are mapped with {@code mongo}.
     *
     * @param configuration the configuration of the datastore
     * @param classes the domain classes
     * @param secondary whether the datastore is secondary to GORM for Hibernate
     * @return the setup
     */
    static MongoDatastoreSetup of(PropertyResolver configuration, Collection<Class> classes, boolean secondary) {
        Collection<Class> mapped = secondary ? classes.findAll { Class cls -> isMappedClass(cls) } : classes
        new MongoDatastoreSetup(configuration, mapped, secondary)
    }

    /** Whether a datastore secondary to GORM for Hibernate maps the class. */
    static boolean isMappedClass(Class cls) {
        MongoEntity.isAssignableFrom(cls) || DATASTORE_TYPE == ClassPropertyFetcher.getStaticPropertyValue(cls, GormProperties.MAPPING_STRATEGY, String)
    }
}
