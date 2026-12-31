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
package org.grails.datastore.gorm.plugin.support

import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.support.GenericApplicationContext
import spock.lang.AutoCleanup
import spock.lang.Specification

class BeanDefinitionsSupportSpec extends Specification {

    @AutoCleanup
    GenericApplicationContext context = new GenericApplicationContext()

    /** Bean builder DSL of the shapes a datastore's Spring initializer uses. */
    private static final Closure DATASTORE_BEANS = { ->
        supportDatastore(SupportDatastore) { bean ->
            bean.primary = true
            name = 'described'
        }
        supportTransactionManager(supportDatastore: 'createTransactionManager') { bean ->
            bean.primary = true
        }
        supportPersistenceInterceptor(SupportPersistenceInterceptor) { bean ->
            bean.autowire = true
        }
        springConfig.addAlias('supportMappingContext', 'supportDatastore')
    }

    void setup() {
        context.allowBeanDefinitionOverriding = false
    }

    void 'the beans the closure describes are registered as the bean builder defines them'() {
        when:
        BeanDefinitionsSupport.registerMissing(context, DATASTORE_BEANS, getClass().classLoader)
        context.refresh()

        then: 'a factory-method bean keeps its factory method'
        BeanDefinition transactionManager = context.getBeanDefinition('supportTransactionManager')
        transactionManager.factoryBeanName == 'supportDatastore'
        transactionManager.factoryMethodName == 'createTransactionManager'
        transactionManager.primary
        context.getBean('supportTransactionManager') instanceof SupportTransactionManager

        and: 'a bean keeps its autowiring and its property values'
        ((AbstractBeanDefinition) context.getBeanDefinition('supportPersistenceInterceptor')).autowireMode ==
                AutowireCapableBeanFactory.AUTOWIRE_BY_NAME
        context.getBean('supportPersistenceInterceptor', SupportPersistenceInterceptor).supportDatastore.is(context.getBean('supportDatastore'))
        context.getBean('supportDatastore', SupportDatastore).name == 'described'

        and: 'an alias the closure gives a bean is registered'
        context.getAliases('supportDatastore') as List == ['supportMappingContext']
        context.getBean('supportMappingContext').is(context.getBean('supportDatastore'))
    }

    void 'a name the context already has as #registeredAs is kept and the bean described under it is left out'() {
        given: 'the bean another plugin or the application provides under one of the names'
        SupportTransactionManager provided = new SupportTransactionManager()
        register(context, provided)

        when:
        BeanDefinitionsSupport.registerMissing(context, DATASTORE_BEANS, getClass().classLoader)
        context.refresh()

        then: 'the context starts without a name being defined twice, and the name is the provided bean'
        context.getBean('supportTransactionManager').is(provided)

        and: 'the rest of the beans are registered'
        context.getBean('supportDatastore') instanceof SupportDatastore
        context.getBean('supportPersistenceInterceptor') instanceof SupportPersistenceInterceptor

        where:
        registeredAs   | register
        'a definition' | { GenericApplicationContext registry, SupportTransactionManager bean ->
            registry.registerBeanDefinition('supportTransactionManager', new RootBeanDefinition(SupportTransactionManager, { bean }))
        }
        'a singleton'  | { GenericApplicationContext registry, SupportTransactionManager bean ->
            registry.beanFactory.registerSingleton('supportTransactionManager', bean)
        }
        'an alias'     | { GenericApplicationContext registry, SupportTransactionManager bean ->
            registry.registerBeanDefinition('providedTransactionManager', new RootBeanDefinition(SupportTransactionManager, { bean }))
            registry.registerAlias('providedTransactionManager', 'supportTransactionManager')
        }
    }

    void 'an alias whose name the context already uses is left out'() {
        given: 'a bean under the name the closure gives an alias'
        Object provided = new Object()
        context.registerBeanDefinition('supportMappingContext', new RootBeanDefinition(Object, { provided }))

        when:
        BeanDefinitionsSupport.registerMissing(context, DATASTORE_BEANS, getClass().classLoader)
        context.refresh()

        then: 'the bean keeps the name, and the bean the alias was for is registered'
        context.getBean('supportMappingContext').is(provided)
        !context.isAlias('supportMappingContext')
        context.getBean('supportDatastore') instanceof SupportDatastore
    }

    void 'what the closure describes is registered only once it has been described in full'() {
        given: 'a closure that fails part way through'
        Closure failing = { ->
            supportDatastore(SupportDatastore)
            throw new IllegalStateException('described in part')
        }

        when:
        BeanDefinitionsSupport.registerMissing(context, failing, getClass().classLoader)

        then:
        thrown(IllegalStateException)

        and: 'nothing of it reached the context'
        !context.containsBeanDefinition('supportDatastore')
    }
}

class SupportDatastore {

    String name

    SupportTransactionManager createTransactionManager() {
        new SupportTransactionManager()
    }
}

class SupportTransactionManager {
}

class SupportPersistenceInterceptor {

    SupportDatastore supportDatastore
}
