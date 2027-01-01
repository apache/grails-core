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

package org.grails.testing.gorm.spock

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import org.spockframework.runtime.extension.IMethodInterceptor
import org.spockframework.runtime.extension.IMethodInvocation

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.convert.converter.Converter
import org.springframework.core.convert.support.ConfigurableConversionService

import grails.testing.gorm.DataTest
import org.grails.datastore.gorm.validation.constraints.builtin.UniqueConstraint
import org.grails.datastore.gorm.validation.constraints.eval.DefaultConstraintEvaluator
import org.grails.datastore.gorm.validation.constraints.registry.ConstraintRegistry
import org.grails.datastore.gorm.validation.constraints.registry.DefaultConstraintRegistry
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import org.grails.datastore.mapping.transactions.DatastoreTransactionManager
import org.grails.testing.UnitTestBeans
import org.grails.validation.ConstraintEvalUtils

@CompileStatic
class DataTestSetupSpecInterceptor implements IMethodInterceptor {

    public static Boolean IS_OLD_SETUP = false
    public static final BEAN_NAME = 'validateableConstraintsEvaluator'
    private static Class constraintsEvaluator = DefaultConstraintEvaluator

    @Override
    void intercept(IMethodInvocation invocation) throws Throwable {
        configureDataTest((DataTest) invocation.instance)
        invocation.proceed()
    }

    @CompileDynamic
    void setupDataTestBeans(DataTest testInstance) {

        ConfigurableListableBeanFactory beanFactory = testInstance.applicationContext.beanFactory
        // Each is registered only under a name nothing has registered, as the context's stand-ins are, so a bean the test
        // registers under the name, however it does, is the one it gets. The in-memory datastore's beans replace one of
        // the framework or of an included plugin, such as the domain class plugin's mapping context and constraints
        // evaluator, since the domain classes the test mocks are mapped and validated with them.
        Closure<Boolean> registersOwn = { String name -> UnitTestBeans.registersOwn(beanFactory, name, true) }
        testInstance.defineBeans {
            ConfigurableConversionService conversionService = application.mainContext.getEnvironment().getConversionService()
            conversionService.addConverter(new Converter<String, Class>() {
                @Override
                Class convert(String source) {
                    Class.forName(source)
                }
            })
            if (registersOwn('grailsDatastore')) {
                grailsDatastore(SimpleMapDatastore, DatastoreUtils.createPropertyResolver(application.config), application.config?.dataSources?.keySet() ?: ([] as Set<String>), testInstance.domainClassesToMock ?: [] as Class<?>[])
            }

            if (registersOwn('constraintRegistry')) {
                constraintRegistry(DefaultConstraintRegistry, ref('messageSource'))
            }
            if (registersOwn('grailsDomainClassMappingContext')) {
                grailsDomainClassMappingContext(grailsDatastore: 'getMappingContext')
            }

            if (registersOwn(BEAN_NAME)) {
                "${BEAN_NAME}"(constraintsEvaluator, ref('constraintRegistry'), ref('grailsDomainClassMappingContext'),
                        ConstraintEvalUtils.getDefaultConstraints(application.config), true, ConstraintEvalUtils.getDefaultNullable(application.config))
            }

            if (registersOwn('transactionManager')) {
                transactionManager(DatastoreTransactionManager) {
                    datastore = ref('grailsDatastore')
                }
            }
        }

        if (!IS_OLD_SETUP) {
            testInstance.grailsApplication.setMappingContext(
                    testInstance.applicationContext.getBean('grailsDomainClassMappingContext', MappingContext)
            )
        }
    }

    void configureDataTest(DataTest testInstance) {
        setupDataTestBeans(testInstance)
        ConfigurableApplicationContext applicationContext = (ConfigurableApplicationContext) testInstance.applicationContext
        applicationContext.getBean('constraintRegistry', ConstraintRegistry).addConstraint(UniqueConstraint)

        if (!testInstance.domainsHaveBeenMocked) {
            def classes = testInstance.domainClassesToMock
            if (classes) {
                testInstance.mockDomains(classes)
            }
            testInstance.domainsHaveBeenMocked = true
        }
    }

}
