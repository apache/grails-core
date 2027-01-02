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
package org.apache.grails.core

import java.util.function.Supplier

import groovy.transform.CompileStatic

import org.springframework.boot.WebApplicationType
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

import grails.boot.GrailsApp

/**
 * What {@link CustomMetaClassLookupSpec} runs inside a Groovy runtime of its own, loaded by the
 * class loader {@link CustomMetaClassLookupProbe} builds. It starts and closes applications and says
 * what Groovy's metaclass creation handle, and the class loader that records every custom metaclass
 * looked up, saw meanwhile. The results are strings, the one type both sides of the class loader
 * boundary share without conversion.
 */
@CompileStatic
class CustomMetaClassLookupScenario {

    /** The class whose metaclass the scenario creates once the application runs. */
    static final String TARGET_LOOKUP = "groovy.runtime.metaclass.${CustomMetaClassLookupTarget.name}MetaClass"

    @SuppressWarnings('unchecked')
    static Map<String, String> run(String scenario) {
        Map<String, String> result = [:]
        Supplier<List<String>> lookups = (Supplier<List<String>>) CustomMetaClassLookupScenario.classLoader
        result.lookupOffBefore = lookupOff()
        switch (scenario) {
            case 'one':
                int before = lookups.get().size()
                ConfigurableApplicationContext context = start(CustomMetaClassLookupConfiguration)
                result.startupLookups = String.valueOf(lookups.get().size() - before)
                result.lookupOffWhileRunning = lookupOff()
                result.targetMetaClass = GroovySystem.metaClassRegistry.getMetaClass(CustomMetaClassLookupTarget).getClass().name
                result.targetLookedUp = String.valueOf(lookups.get().contains(TARGET_LOOKUP))
                context.close()
                result.lookupOffAfterClose = lookupOff()
                break
            case 'two':
                ConfigurableApplicationContext first = start(CustomMetaClassLookupConfiguration)
                ConfigurableApplicationContext second = start(CustomMetaClassLookupConfiguration)
                result.lookupOffWhileBothRun = lookupOff()
                first.close()
                result.lookupOffWhileSecondRuns = lookupOff()
                second.close()
                result.lookupOffAfterBothClose = lookupOff()
                break
            case 'failed':
                try {
                    start(FailingCustomMetaClassLookupConfiguration)
                    result.started = 'true'
                }
                catch (RuntimeException ignored) {
                    result.started = 'false'
                }
                result.lookupOffAfterFailure = lookupOff()
                break
            default:
                throw new IllegalArgumentException("Unknown scenario [$scenario]")
        }
        result
    }

    private static ConfigurableApplicationContext start(Class<?> source) {
        GrailsApp app = new GrailsApp(source)
        app.webApplicationType = WebApplicationType.NONE
        app.registerShutdownHook = false
        app.run()
    }

    private static String lookupOff() {
        String.valueOf(GroovySystem.metaClassRegistry.metaClassCreationHandler.disableCustomMetaClassLookup)
    }
}

/**
 * The class a custom metaclass is compiled for, and whose metaclass nothing creates until the
 * scenario asks for it.
 */
@CompileStatic
class CustomMetaClassLookupTarget {
}

@Configuration
class CustomMetaClassLookupConfiguration {
}

@Configuration
class FailingCustomMetaClassLookupConfiguration {

    @Bean
    String failingBean() {
        throw new IllegalStateException('fails to start on purpose')
    }
}
