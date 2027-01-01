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
package org.grails.plugin.hibernate

import groovy.transform.CompileStatic

import org.springframework.core.env.PropertyResolver

import org.grails.datastore.mapping.core.connections.AbstractConnectionSources
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.orm.hibernate.cfg.Settings

/**
 * What {@link HibernateDatastoreConfiguration} builds the datastore from: the configuration, the classes it maps and
 * the names of the data sources it connects to.
 *
 * <p>A context that is not a Grails application registers one as a singleton under {@link #BEAN_NAME} before the
 * configuration is read. In a Grails application the configuration builds one from the {@code grailsApplication}.</p>
 */
@CompileStatic
class HibernateDatastoreSetup {

    static final String BEAN_NAME = 'hibernateDatastoreSetup'

    /** The configuration of the datastore. */
    final PropertyResolver configuration

    /** The classes the datastore maps. */
    final Class[] persistentClasses

    /** The names of the data sources, the default connection source first. */
    final Set<String> dataSourceNames

    HibernateDatastoreSetup(PropertyResolver configuration, Collection<Class> persistentClasses) {
        this(configuration, persistentClasses, dataSourceNames(configuration))
    }

    HibernateDatastoreSetup(PropertyResolver configuration, Collection<Class> persistentClasses, Collection<String> dataSourceNames) {
        this.configuration = configuration
        this.persistentClasses = (persistentClasses ?: []) as Class[]
        this.dataSourceNames = Collections.unmodifiableSet(new LinkedHashSet<String>(dataSourceNames))
    }

    /**
     * The names of the data sources the configuration defines: the default connection source, which the datastore
     * always creates, followed by those under {@code dataSources} in the order they are configured.
     *
     * @param configuration the configuration, or {@code null} for none
     * @return the names
     */
    static Set<String> dataSourceNames(PropertyResolver configuration) {
        Set<String> names = new LinkedHashSet<String>([ConnectionSource.DEFAULT])
        if (configuration != null) {
            Map dataSources = configuration.getProperty(Settings.SETTING_DATASOURCES, Map, Collections.emptyMap())
            if (dataSources) {
                names.addAll(dataSourceNames((Map<String, Object>) dataSources))
            }
        }
        names
    }

    /**
     * The names of the data sources a {@code dataSources} map defines, a key with a dot naming the data source before
     * it.
     */
    static Set<String> dataSourceNames(Map<String, Object> dataSources) {
        AbstractConnectionSources.toValidConnectionSourceNames(dataSources)
    }
}
