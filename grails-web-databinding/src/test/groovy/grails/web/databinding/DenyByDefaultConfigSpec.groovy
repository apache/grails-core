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
package grails.web.databinding

import grails.config.Config
import grails.config.Settings
import grails.core.DefaultGrailsApplication
import grails.databinding.SimpleMapDataBindingSource
import grails.util.Holders
import org.grails.config.PropertySourcesConfig
import org.grails.web.databinding.BindingIncludeLists

import spock.lang.Specification
import spock.lang.Unroll

class DenyByDefaultConfigSpec extends Specification {

    private Config originalConfig
    private Object originalApplication

    void setup() {
        originalConfig = Holders.config
        originalApplication = Holders.findApplication()
        Holders.grailsApplication = null
        Holders.setConfig(null)
    }

    void cleanup() {
        DataBindingUtils.clearBindingCaches()
        GrailsWebDataBinder.resetWarnedBindingShapes()
        Holders.setConfig(originalConfig)
        Holders.grailsApplication = originalApplication
    }

    void 'standalone binds read an absent setting without invoking map navigation'() {
        given:
        def config = new PropertySourcesConfig(initialConfig) {
            @Override
            Object get(Object key) {
                throw new AssertionError("Map navigation for $key")
            }
        }
        config.remove(Settings.DATABINDING_DENY_BY_DEFAULT)
        Holders.setConfig(config)

        expect:
        bindCompatibilityProperty() == 'bound'
        bindCompatibilityProperty() == 'bound'

        where:
        initialConfig << [[:], [grails: [databinding: [denyByDefault: true]]]]
    }

    void 'standalone #api follows #write replacing #initial in #shape configuration'() {
        given:
        def config = new PropertySourcesConfig(shape == 'flat'
                ? [(Settings.DATABINDING_DENY_BY_DEFAULT): initial]
                : [grails: [databinding: [denyByDefault: initial]]])
        Holders.setConfig(config)

        expect:
        bindGeneratedCommand(api) == before

        when:
        if (write == 'setAt') {
            config.setAt(Settings.DATABINDING_DENY_BY_DEFAULT, !initial)
        } else {
            config.put(Settings.DATABINDING_DENY_BY_DEFAULT, !initial)
        }

        then:
        bindGeneratedCommand(api) == after

        when:
        DataBindingUtils.clearBindingCaches()

        then:
        bindGeneratedCommand(api) == after

        where:
        initial || before  | after
        false   || 'bound' | null
        true    || null    | 'bound'
        combined:
        shape << ['flat', 'nested']
        combined:
        write << ['setAt', 'put']
        combined:
        api << ['GrailsWebDataBinder', 'DataBindingUtils']
    }

    private static String bindGeneratedCommand(String api) {
        def command = new DenyByDefaultCommand()
        def input = [allowed: 'allowed', compatibilityProperty: 'bound', forbidden: 'forbidden']
        if (api == 'GrailsWebDataBinder') {
            new GrailsWebDataBinder(null).bind(command, new SimpleMapDataBindingSource(input))
        } else {
            DataBindingUtils.bindObjectToDomainInstance(null, command, input, null, null, null)
        }
        assert command.allowed == 'allowed'
        assert command.forbidden == null
        command.compatibilityProperty
    }

    void 'binding follows in-place config updates, application replacement and a Holders reset'() {
        given:
        def originalServletContext = Holders.servletContext
        def originalPluginManager = Holders.pluginManager
        def config = new PropertySourcesConfig()
        def application = new DefaultGrailsApplication()
        application.setConfig(config)
        Holders.setGrailsApplication(application)

        expect:
        bindCompatibilityProperty() == 'bound'

        when:
        config.setAt(Settings.DATABINDING_DENY_BY_DEFAULT, 'true')

        then:
        bindCompatibilityProperty() == null

        when:
        config.setAt(Settings.DATABINDING_DENY_BY_DEFAULT, ' false ')

        then:
        bindCompatibilityProperty() == 'bound'

        when:
        def replacement = new DefaultGrailsApplication()
        replacement.setConfig(new PropertySourcesConfig([grails: [databinding: [denyByDefault: true]]]))
        Holders.setGrailsApplication(replacement)
        Holders.setConfig(config)

        then: 'the application config takes precedence over the standalone config'
        bindCompatibilityProperty() == null

        when:
        Holders.reset()

        then:
        bindCompatibilityProperty() == 'bound'

        cleanup:
        Holders.setServletContext(originalServletContext)
        Holders.setPluginManager(originalPluginManager)
    }

    private static String bindCompatibilityProperty() {
        def target = new DenyByDefaultTarget()
        new GrailsWebDataBinder(null).bind(target, new SimpleMapDataBindingSource(compatibilityProperty: 'bound'))
        target.compatibilityProperty
    }

    @Unroll
    void 'flat deny-by-default configuration value #configuredValue controls secure binding'() {
        given:
        if (configuredValue != null) {
            Holders.setConfig(new PropertySourcesConfig([(Settings.DATABINDING_DENY_BY_DEFAULT): configuredValue]))
        } else {
            Holders.setConfig(new PropertySourcesConfig([:]))
        }
        def target = new DenyByDefaultTarget()

        when:
        new GrailsWebDataBinder(Holders.findApplication()).bind(
                target, new SimpleMapDataBindingSource([allowed: 'allowed', compatibilityProperty: 'compatibility']))

        then:
        target.allowed == 'allowed'
        target.compatibilityProperty == expectedCompatibilityValue

        where:
        configuredValue || expectedCompatibilityValue
        null            || 'compatibility'
        false           || 'compatibility'
        'false'         || 'compatibility'
        'FALSE'         || 'compatibility'
        ' false '       || 'compatibility'
        true            || null
        'true'          || null
    }

    @Unroll
    void 'the include list of a type follows deny-by-default configuration value #configuredValue'() {
        given:
        Holders.setConfig(new PropertySourcesConfig([(Settings.DATABINDING_DENY_BY_DEFAULT): configuredValue]))

        expect:
        BindingIncludeLists.propertyNames(DenyByDefaultTarget) == expected

        where:
        configuredValue || expected
        false           || ['allowed', 'compatibilityProperty']
        true            || ['allowed']
    }

    @Unroll
    void 'unrecognised configuration value #configuredValue fails closed through the public binding API'() {
        given:
        Holders.setConfig(new PropertySourcesConfig([(Settings.DATABINDING_DENY_BY_DEFAULT): configuredValue]))
        def target = new DenyByDefaultTarget()

        when:
        DataBindingUtils.bindObjectToDomainInstance(
                null, target, [allowed: 'allowed', compatibilityProperty: 'compatibility'], null, null, null)

        then:
        target.allowed == 'allowed'
        target.compatibilityProperty == null

        where:
        configuredValue << ['flase', '', 'off', 'no', 'yes', 'on', 0, 1]
    }

}

class DenyByDefaultCommand {
    String allowed
    String compatibilityProperty
    String forbidden

    static constraints = {
        allowed bindable: true
        forbidden bindable: false
    }
}

class DenyByDefaultTarget {
    public static final List $defaultDatabindingWhiteList = ['allowed']
    public static final List $legacyDatabindingWhiteList = ['allowed', 'compatibilityProperty']

    String allowed
    String compatibilityProperty
}
