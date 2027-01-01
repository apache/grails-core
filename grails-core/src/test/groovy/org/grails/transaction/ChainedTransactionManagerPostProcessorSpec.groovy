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

package org.grails.transaction

import grails.spring.BeanBuilder
import org.grails.config.PropertySourcesConfig
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary
import org.springframework.core.Ordered
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.AutoCleanup
import spock.lang.Specification

class ChainedTransactionManagerPostProcessorSpec extends Specification {

    @AutoCleanup
    AnnotationConfigApplicationContext context

    void "transactionManager bean should get replaced when there are multiple transaction manager beans"() {
        given:
        def bb = new BeanBuilder()
        def config = new PropertySourcesConfig()
        bb.beans {
            chainedTransactionManagerPostProcessor(ChainedTransactionManagerPostProcessor, config)
            transactionManager(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager")
            transactionManager_ds1(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager_ds1")
            transactionManager_ds2(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager_ds2")
        }
        when:
        def applicationContext = bb.createApplicationContext()
        def transactionManager = applicationContext.getBean("transactionManager")
        def tmNames = transactionManager.transactionManagers.collect { it.name }
        then:
        transactionManager instanceof ChainedTransactionManager
        transactionManager.transactionManagers.size()==3
        applicationContext.getBean('$primaryTransactionManager').name == 'transactionManager'
        tmNames.containsAll(['transactionManager', 'transactionManager_ds1', 'transactionManager_ds2'])
    }
    
    void "transactionManager bean should get replaced when are only 2 transaction manager beans"() {
        given:
        def bb = new BeanBuilder()
        def config = new PropertySourcesConfig()
        bb.beans {
            chainedTransactionManagerPostProcessor(ChainedTransactionManagerPostProcessor, config)
            transactionManager(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager")
            transactionManager_ds1(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager_ds1")
        }
        when:
        def applicationContext = bb.createApplicationContext()
        def transactionManager = applicationContext.getBean("transactionManager")
        def tmNames = transactionManager.transactionManagers.collect { it.name }
        then:
        transactionManager instanceof ChainedTransactionManager
        transactionManager.transactionManagers.size()==2
        applicationContext.getBean('$primaryTransactionManager').name == 'transactionManager'
        tmNames.containsAll(['transactionManager', 'transactionManager_ds1'])
    }

    void "transactionManager bean should not get replaced when there is only one transactionManager"() {
        given:
        def bb = new BeanBuilder()
        def config = new PropertySourcesConfig()
        bb.beans {
            chainedTransactionManagerPostProcessor(ChainedTransactionManagerPostProcessor, config)
            transactionManagerPostProcessor(TransactionManagerPostProcessor)
            transactionManager(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager")
        }
        when:
        def applicationContext = bb.createApplicationContext()
        def transactionManager = applicationContext.getBean("transactionManager")
        then:
        !(transactionManager instanceof ChainedTransactionManager)
    }
    
    void "transactionManager bean should not get replaced when additional datasources aren't transactional by map syntax"() {
        given:
        def bb = new BeanBuilder()
        def config = new PropertySourcesConfig()
        config['dataSources.ds1.transactional'] = false
        config['dataSources.ds2.transactional'] = false
        bb.beans {
            chainedTransactionManagerPostProcessor(ChainedTransactionManagerPostProcessor, config)
            transactionManager(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager")
            transactionManager_ds1(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager_ds1")
            transactionManager_ds2(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager_ds2")
        }
        when:
        def applicationContext = bb.createApplicationContext()
        def transactionManager = applicationContext.getBean("transactionManager")
        then:
        !(transactionManager instanceof ChainedTransactionManager)
    }

    void "transactionManager bean should not get replaced when additional datasources aren't transactional by dot syntax"() {
        given:
        def bb = new BeanBuilder()
        def config = new PropertySourcesConfig()
        config.dataSources.ds1.transactional = false
        config.dataSources.ds2.transactional = false
        bb.beans {
            chainedTransactionManagerPostProcessor(ChainedTransactionManagerPostProcessor, config)
            transactionManager(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager")
            transactionManager_ds1(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager_ds1")
            transactionManager_ds2(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager_ds2")
        }
        when:
        def applicationContext = bb.createApplicationContext()
        def transactionManager = applicationContext.getBean("transactionManager")
        then:
        !(transactionManager instanceof ChainedTransactionManager)
    }

    
    void "transactionManager bean should get replaced when one of the additional datasources is transactional"() {
        given:
        def bb = new BeanBuilder()
        def config = new PropertySourcesConfig()
        config['dataSources.ds1.transactional'] = false
        config['dataSources.ds2.transactional'] = true
        bb.beans {
            chainedTransactionManagerPostProcessor(ChainedTransactionManagerPostProcessor, config)
            transactionManager(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager")
            transactionManager_ds1(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager_ds1")
            transactionManager_ds2(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager_ds2")
        }
        when:
        def applicationContext = bb.createApplicationContext()
        def transactionManager = applicationContext.getBean("transactionManager")
        def tmNames = transactionManager.transactionManagers.collect { it.name }
        then:
        transactionManager instanceof ChainedTransactionManager
        transactionManager.transactionManagers.size()==2
        applicationContext.getBean('$primaryTransactionManager').name == 'transactionManager'
        tmNames.containsAll(['transactionManager', 'transactionManager_ds2'])
    }
    
    void "it should be possible to blacklist transaction manager beans that shouldn't be added to the chained transaction manager"() {
        given:
        def bb = new BeanBuilder()
        def config = new PropertySourcesConfig()
        bb.beans {
            def blacklistPattern='customTransactionManager'
            chainedTransactionManagerPostProcessor(ChainedTransactionManagerPostProcessor, config, null, blacklistPattern)
            transactionManager(ChainedTransactionManagerTests.TestPlatformTransactionManager, "transactionManager")
            customTransactionManager(ChainedTransactionManagerTests.TestPlatformTransactionManager, "customTransactionManager")
        }
        when:
        def applicationContext = bb.createApplicationContext()
        def transactionManager = applicationContext.getBean("transactionManager")
        then:
        !(transactionManager instanceof ChainedTransactionManager)
    }

    void "a transactionManager an @Bean method declares is renamed and chained with the other transaction managers"() {
        given: 'transaction managers that @Bean methods declare, the primary one under the name transactionManager'
        context = contextOf(BeanMethodTransactionManagers)

        when:
        context.refresh()
        def transactionManager = context.getBean('transactionManager')

        then: 'the @Bean method\'s transaction manager is renamed, and a primary chained transaction manager takes the name'
        transactionManager instanceof ChainedTransactionManager
        transactionManager.transactionManagers*.name == ['transactionManager', 'transactionManager_ds1']
        context.getBean('$primaryTransactionManager').name == 'transactionManager'
        context.beanFactory.getMergedBeanDefinition('transactionManager').primary
        !context.beanFactory.getMergedBeanDefinition('$primaryTransactionManager').primary

        and: 'the renamed definition is still the @Bean method\'s'
        context.beanFactory.getMergedBeanDefinition('$primaryTransactionManager').factoryMethodName == 'transactionManager'

        and: 'nothing was created while the definitions were post-processed'
        context.getBean(CreatedSingletonsProbe).createdWhilePostProcessing == []
    }

    void "a transactionManager an instance factory method declares without a bean class is renamed and chained"() {
        given:
        def bb = new BeanBuilder()
        bb.beans {
            chainedTransactionManagerPostProcessor(ChainedTransactionManagerPostProcessor, new PropertySourcesConfig())
            transactionManagerFactory(TransactionManagerFactory)
            transactionManager(transactionManagerFactory: 'create', 'transactionManager')
            transactionManager_ds1(ChainedTransactionManagerTests.TestPlatformTransactionManager, 'transactionManager_ds1')
        }

        when:
        def applicationContext = bb.createApplicationContext()
        def transactionManager = applicationContext.getBean('transactionManager')

        then:
        transactionManager instanceof ChainedTransactionManager
        transactionManager.transactionManagers*.name == ['transactionManager', 'transactionManager_ds1']
        applicationContext.getBean('$primaryTransactionManager').name == 'transactionManager'
    }

    void "a transactionManager an @Bean method declares that is already a chained transaction manager is not chained again"() {
        given:
        context = contextOf(BeanMethodChainedTransactionManagers)

        when:
        context.refresh()

        then: 'the declared chained transaction manager keeps the name'
        context.getBean('transactionManager').transactionManagers*.name == ['declared']
        !context.containsBean('$primaryTransactionManager')

        and: 'its type was predicted without creating it'
        context.getBean(CreatedSingletonsProbe).createdWhilePostProcessing == []
    }

    private static AnnotationConfigApplicationContext contextOf(Class configuration) {
        def context = new AnnotationConfigApplicationContext()
        context.registerBean('chainedTransactionManagerPostProcessor', ChainedTransactionManagerPostProcessor,
                new PropertySourcesConfig())
        context.registerBean('createdSingletonsProbe', CreatedSingletonsProbe)
        context.register(configuration)
        context
    }
}

class TransactionManagerFactory {

    PlatformTransactionManager create(String name) {
        new ChainedTransactionManagerTests.TestPlatformTransactionManager(name)
    }
}

@Configuration(proxyBeanMethods = false)
class BeanMethodTransactionManagers {

    @Bean
    @Primary
    PlatformTransactionManager transactionManager() {
        new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager')
    }

    @Bean
    PlatformTransactionManager transactionManager_ds1() {
        new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_ds1')
    }
}

@Configuration(proxyBeanMethods = false)
class BeanMethodChainedTransactionManagers {

    @Bean
    ChainedTransactionManager transactionManager() {
        new ChainedTransactionManager(new ChainedTransactionManagerTests.TestPlatformTransactionManager('declared'))
    }

    @Bean
    PlatformTransactionManager transactionManager_ds1() {
        new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_ds1')
    }
}

/**
 * Records, right after the chained transaction manager's post-processor has run, which of the transaction managers
 * and the configuration classes declaring them had been created by then.
 */
class CreatedSingletonsProbe implements BeanDefinitionRegistryPostProcessor, Ordered {

    List<String> createdWhilePostProcessing

    @Override
    void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        ConfigurableListableBeanFactory beanFactory = (ConfigurableListableBeanFactory) registry
        createdWhilePostProcessing = beanFactory.singletonNames.findAll {
            it.toLowerCase().contains('transactionmanager') && !it.endsWith('PostProcessor')
        }.toList()
    }

    @Override
    int getOrder() {
        // the chained transaction manager's post-processor runs at HIGHEST_PRECEDENCE + 200
        HIGHEST_PRECEDENCE + 201
    }
}
