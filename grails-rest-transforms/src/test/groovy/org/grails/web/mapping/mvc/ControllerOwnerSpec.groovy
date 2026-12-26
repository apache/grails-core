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
package org.grails.web.mapping.mvc

import org.grails.core.DefaultGrailsControllerClass
import spock.lang.Specification

/** Covers the controllers {@code @Resource} generates, which do not name the plugin they come from themselves. */
class ControllerOwnerSpec extends Specification {

    void 'a controller generated for a domain class comes from what the domain class does: #plugin'() {
        given:
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.parseClass("""
            package shelves

            @grails.persistence.Entity
            @grails.rest.Resource
            ${annotation}
            class Shelf { String name }
        """)
        DefaultGrailsControllerClass controller = new DefaultGrailsControllerClass(loader.loadClass('shelves.ShelfController'))

        expect:
        controller.pluginName == null
        ControllerOwner.pluginOf(controller) == plugin

        where:
        annotation                                                          | plugin
        "@grails.plugins.metadata.GrailsPlugin(name='lib', version='1.0')"  | 'lib'
        ''                                                                  | null
    }
}
