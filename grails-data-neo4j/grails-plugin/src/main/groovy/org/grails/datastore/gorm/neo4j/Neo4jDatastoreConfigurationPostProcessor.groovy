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

import org.grails.datastore.gorm.plugin.support.DatastoreConfigurationPostProcessor

/**
 * Reads {@link Neo4jDatastoreConfiguration} into a context that is not a Grails application, building the datastore
 * from a given {@link Neo4jDatastoreSetup}, so that such a context has the beans a Grails application gets from the
 * plugin, registered under the same rule: each only when the context has no bean of its name.
 *
 * <p>It runs after the context's own configuration class post-processor, so the configuration sees the beans the
 * configuration classes of the context declare. A context that has already been started runs no post-processor
 * registered with it, so {@link #read} reads the configuration into such a context directly.</p>
 *
 * @since 10.0
 */
@CompileStatic
class Neo4jDatastoreConfigurationPostProcessor extends DatastoreConfigurationPostProcessor {

    /** The name the post-processor is registered under. */
    static final String BEAN_NAME = 'neo4jDatastoreConfigurationPostProcessor'

    /** What the datastore is built from. */
    final Neo4jDatastoreSetup setup

    Neo4jDatastoreConfigurationPostProcessor(Neo4jDatastoreSetup setup) {
        super(Neo4jDatastoreConfiguration, Neo4jDatastoreSetup.BEAN_NAME, setup)
        this.setup = setup
    }
}
