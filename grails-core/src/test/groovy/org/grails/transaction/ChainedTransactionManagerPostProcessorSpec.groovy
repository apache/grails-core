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

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

import grails.spring.BeanBuilder
import org.grails.config.PropertySourcesConfig
import org.grails.spring.beans.factory.InstanceFactoryBean
import org.springframework.beans.factory.FactoryBean
import org.springframework.beans.factory.SmartFactoryBean
import org.springframework.beans.factory.config.AbstractFactoryBean
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConstructorArgumentValues
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.expression.StandardBeanExpressionResolver
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.ResolvableType
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.jta.JtaTransactionManager
import spock.lang.Specification

class ChainedTransactionManagerPostProcessorSpec extends Specification {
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

    void "discovers uninstantiated singleton InstanceFactoryBean transaction managers without eager instantiation"() {
        given:
        def context = new GenericApplicationContext()
        def registry = context.defaultListableBeanFactory
        registry.beanExpressionResolver = new StandardBeanExpressionResolver()
        def config = new PropertySourcesConfig()
        boolean datastoreCreated = false
        def secondaryTm = new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_secondary')
        def secondaryDs = Stub(DataSource)
        registry.registerBeanDefinition('fakeDatastore', new RootBeanDefinition(FakeDatastore, {
            datastoreCreated = true
            new FakeDatastore(transactionManager: secondaryTm, dataSource: secondaryDs)
        }))
        registry.registerBeanDefinition('transactionManager',
                new RootBeanDefinition(ChainedTransactionManagerTests.TestPlatformTransactionManager, {
                    new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager')
                }))
        registerInstanceFactoryBean(registry, 'transactionManager_secondary', PlatformTransactionManager,
                '#{fakeDatastore.transactionManager}', true)
        registerInstanceFactoryBean(registry, 'dataSource_secondary', DataSource,
                '#{fakeDatastore.dataSource}', true)

        def postProcessor = new ChainedTransactionManagerPostProcessor(config)

        when: 'post-processing runs before any beans are instantiated'
        postProcessor.postProcessBeanDefinitionRegistry(registry)

        then: 'chained transaction manager is registered without instantiating the factory bean or datastore'
        !datastoreCreated
        !registry.containsSingleton('transactionManager_secondary')
        !registry.containsSingleton('dataSource_secondary')
        !registry.containsSingleton('fakeDatastore')
        registry.getBeanDefinition('transactionManager').beanClassName == ChainedTransactionManager.name
        registry.containsBeanDefinition('$primaryTransactionManager')

        when: 'the context refreshes and resolves the chained transaction manager'
        context.refresh()
        def transactionManager = context.getBean('transactionManager')

        then:
        datastoreCreated
        transactionManager instanceof ChainedTransactionManager
        transactionManager.transactionManagers*.name == ['transactionManager', 'transactionManager_secondary']

        cleanup:
        context.close()
    }

    void "discovers uninstantiated singleton InstanceFactoryBean with generic targetType even without OBJECT_TYPE_ATTRIBUTE"() {
        given:
        def registry = new DefaultListableBeanFactory()
        registry.beanExpressionResolver = new StandardBeanExpressionResolver()
        boolean created = false
        registry.registerBeanDefinition('fakeDatastore', new RootBeanDefinition(FakeDatastore, {
            created = true
            new FakeDatastore(transactionManager: new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_secondary'))
        }))
        registry.registerBeanDefinition('transactionManager',
                new RootBeanDefinition(ChainedTransactionManagerTests.TestPlatformTransactionManager, {
                    new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager')
                }))
        registerInstanceFactoryBean(registry, 'transactionManager_secondary', PlatformTransactionManager,
                '#{fakeDatastore.transactionManager}', false)

        when:
        new ChainedTransactionManagerPostProcessor(new PropertySourcesConfig())
                .postProcessBeanDefinitionRegistry(registry)

        then:
        !created
        !registry.containsSingleton('transactionManager_secondary')
        registry.getBeanDefinition('transactionManager').beanClassName == ChainedTransactionManager.name
        registry.containsBeanDefinition('$primaryTransactionManager')
    }

    void "discovers uninstantiated custom FactoryBean inheriting default isSingleton without eager instantiation"() {
        given:
        def registry = new DefaultListableBeanFactory()
        DefaultSingletonTmFactoryBean.instantiated = false
        registry.registerBeanDefinition('transactionManager',
                new RootBeanDefinition(ChainedTransactionManagerTests.TestPlatformTransactionManager))
        def factoryBd = new RootBeanDefinition(DefaultSingletonTmFactoryBean)
        factoryBd.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, PlatformTransactionManager)
        registry.registerBeanDefinition('transactionManager_custom', factoryBd)

        when:
        new ChainedTransactionManagerPostProcessor(new PropertySourcesConfig())
                .postProcessBeanDefinitionRegistry(registry)

        then:
        !DefaultSingletonTmFactoryBean.instantiated
        !registry.containsSingleton('transactionManager_custom')
        registry.getBeanDefinition('transactionManager').beanClassName == ChainedTransactionManager.name
        registry.containsBeanDefinition('$primaryTransactionManager')
    }

    void "excludes prototype and non-singleton regular beans and FactoryBeans without eager instantiation"() {
        given:
        def registry = new DefaultListableBeanFactory()
        registry.beanExpressionResolver = new StandardBeanExpressionResolver()
        PrototypeTmFactoryBean.instantiated = false
        PrototypeInstanceFactoryBean.instantiated = false
        PrototypeSmartTmFactoryBean.instantiated = false
        ConfigurableAbstractTmFactoryBean.instantiated = false
        boolean factoryCreated = false

        registry.registerBeanDefinition('transactionManager',
                new RootBeanDefinition(ChainedTransactionManagerTests.TestPlatformTransactionManager))

        // Prototype regular bean
        def protoRegular = new RootBeanDefinition(ChainedTransactionManagerTests.TestPlatformTransactionManager)
        protoRegular.scope = BeanDefinition.SCOPE_PROTOTYPE
        registry.registerBeanDefinition('transactionManager_protoRegular', protoRegular)

        // Custom non-singleton scoped regular bean
        def customScopeRegular = new RootBeanDefinition(ChainedTransactionManagerTests.TestPlatformTransactionManager)
        customScopeRegular.scope = 'request'
        registry.registerBeanDefinition('transactionManager_requestRegular', customScopeRegular)

        // Child regular bean inheriting prototype scope from parent
        def protoParent = new RootBeanDefinition()
        protoParent.abstract = true
        protoParent.scope = BeanDefinition.SCOPE_PROTOTYPE
        registry.registerBeanDefinition('protoParent', protoParent)
        def childRegular = new GenericBeanDefinition()
        childRegular.parentName = 'protoParent'
        childRegular.beanClass = ChainedTransactionManagerTests.TestPlatformTransactionManager
        registry.registerBeanDefinition('transactionManager_childRegular', childRegular)

        // Prototype-scoped InstanceFactoryBean
        def protoInstanceFb = registerInstanceFactoryBean(registry, 'transactionManager_protoInstance',
                PlatformTransactionManager, '#{fakeDatastore.transactionManager}', true)
        protoInstanceFb.scope = BeanDefinition.SCOPE_PROTOTYPE

        // Child InstanceFactoryBean inheriting prototype scope from parent
        def childInstanceFb = new GenericBeanDefinition()
        childInstanceFb.parentName = 'protoParent'
        childInstanceFb.beanClass = InstanceFactoryBean
        childInstanceFb.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, PlatformTransactionManager)
        registry.registerBeanDefinition('transactionManager_childInstance', childInstanceFb)

        // Singleton-scoped FactoryBean overriding isSingleton() -> false
        def protoFactory = new RootBeanDefinition(PrototypeTmFactoryBean)
        protoFactory.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, PlatformTransactionManager)
        registry.registerBeanDefinition('transactionManager_protoFactory', protoFactory)

        // Singleton-scoped InstanceFactoryBean subclass overriding isSingleton() -> false
        def protoInstanceSubclass = new RootBeanDefinition(PrototypeInstanceFactoryBean)
        protoInstanceSubclass.setTargetType(ResolvableType.forClassWithGenerics(PrototypeInstanceFactoryBean, PlatformTransactionManager))
        protoInstanceSubclass.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, PlatformTransactionManager)
        registry.registerBeanDefinition('transactionManager_protoSubclass', protoInstanceSubclass)

        // Singleton-scoped SmartFactoryBean overriding isPrototype() -> true
        def protoSmartFactory = new RootBeanDefinition(PrototypeSmartTmFactoryBean)
        protoSmartFactory.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, PlatformTransactionManager)
        registry.registerBeanDefinition('transactionManager_protoSmart', protoSmartFactory)

        // Singleton-scoped AbstractFactoryBean (mutable singleton flag cannot be trusted uninstantiated)
        def abstractFactory = new RootBeanDefinition(ConfigurableAbstractTmFactoryBean)
        abstractFactory.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, PlatformTransactionManager)
        registry.registerBeanDefinition('transactionManager_abstractFactory', abstractFactory)

        // Already-instantiated FactoryBean singleton whose isSingleton() returns false
        def instantiatedProtoFb = new RootBeanDefinition(PrototypeTmFactoryBean)
        instantiatedProtoFb.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, PlatformTransactionManager)
        registry.registerBeanDefinition('transactionManager_alreadyInstantiatedProto', instantiatedProtoFb)
        registry.getBean('&transactionManager_alreadyInstantiatedProto')
        PrototypeTmFactoryBean.instantiated = false

        // Factory-method FactoryBean whose concrete implementation is unknown until invocation
        registry.registerBeanDefinition('tmFactoryConfig', new RootBeanDefinition(FactoryMethodConfig, {
            factoryCreated = true
            new FactoryMethodConfig()
        }))
        def factoryMethodBd = new RootBeanDefinition()
        factoryMethodBd.factoryBeanName = 'tmFactoryConfig'
        factoryMethodBd.factoryMethodName = 'transactionManager_fromMethod'
        factoryMethodBd.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, PlatformTransactionManager)
        registry.registerBeanDefinition('transactionManager_fromMethod', factoryMethodBd)

        // Supplier-backed FactoryBean whose non-final declared class could return a non-singleton subclass
        boolean supplierInvoked = false
        def supplierBd = new RootBeanDefinition(DefaultSingletonTmFactoryBean, {
            supplierInvoked = true
            new NonSingletonDefaultTmFactoryBeanSubclass()
        })
        supplierBd.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, PlatformTransactionManager)
        registry.registerBeanDefinition('transactionManager_fromSupplier', supplierBd)

        when:
        new ChainedTransactionManagerPostProcessor(new PropertySourcesConfig())
                .postProcessBeanDefinitionRegistry(registry)

        then: 'none of the prototype or non-singleton candidates trigger chaining or eager instantiation'
        registry.getBeanDefinition('transactionManager').beanClassName ==
                ChainedTransactionManagerTests.TestPlatformTransactionManager.name
        !registry.containsBeanDefinition('$primaryTransactionManager')
        !PrototypeTmFactoryBean.instantiated
        !PrototypeInstanceFactoryBean.instantiated
        !PrototypeSmartTmFactoryBean.instantiated
        !ConfigurableAbstractTmFactoryBean.instantiated
        !factoryCreated
        !supplierInvoked
        !registry.containsSingleton('transactionManager_protoInstance')
        !registry.containsSingleton('transactionManager_childInstance')
        !registry.containsSingleton('transactionManager_protoFactory')
        !registry.containsSingleton('transactionManager_protoSubclass')
        !registry.containsSingleton('transactionManager_protoSmart')
        !registry.containsSingleton('transactionManager_abstractFactory')
        !registry.containsSingleton('transactionManager_fromMethod')
        !registry.containsSingleton('transactionManager_fromSupplier')
    }

    void "discovers an already-instantiated singleton FactoryBean without instantiating its product"() {
        given:
        def registry = new DefaultListableBeanFactory()
        AlreadyInstantiatedSingletonTmFactoryBean.productCreated = false
        registry.registerBeanDefinition('transactionManager',
                new RootBeanDefinition(ChainedTransactionManagerTests.TestPlatformTransactionManager))
        def factoryBd = new RootBeanDefinition(AlreadyInstantiatedSingletonTmFactoryBean)
        factoryBd.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, PlatformTransactionManager)
        registry.registerBeanDefinition('transactionManager_instantiated', factoryBd)
        registry.getBean('&transactionManager_instantiated')

        when:
        new ChainedTransactionManagerPostProcessor(new PropertySourcesConfig())
                .postProcessBeanDefinitionRegistry(registry)

        then:
        !AlreadyInstantiatedSingletonTmFactoryBean.productCreated
        registry.getBeanDefinition('transactionManager').beanClassName == ChainedTransactionManager.name
        registry.containsBeanDefinition('$primaryTransactionManager')
        def refs = registry.getBeanDefinition('transactionManager')
                .constructorArgumentValues
                .getIndexedArgumentValue(0, List)
                .value
        refs*.beanName == ['$primaryTransactionManager', 'transactionManager_instantiated']
    }

    void "isolates bean discovery across sequential and concurrent registries"() {
        given:
        def postProcessor = new ChainedTransactionManagerPostProcessor(new PropertySourcesConfig())
        def executor = Executors.newFixedThreadPool(2)
        def startLatch = new CountDownLatch(1)

        when: 'two registries with distinct secondary managers are processed concurrently'
        def futureA = executor.submit({ ->
            def reg = new DefaultListableBeanFactory()
            reg.registerBeanDefinition('transactionManager',
                    new RootBeanDefinition(ChainedTransactionManagerTests.TestPlatformTransactionManager))
            registerInstanceFactoryBean(reg, 'transactionManager_alpha', PlatformTransactionManager,
                    '#{fakeDatastore.transactionManager}', true)
            startLatch.await(5, TimeUnit.SECONDS)
            postProcessor.postProcessBeanDefinitionRegistry(reg)
            reg
        })
        def futureB = executor.submit({ ->
            def reg = new DefaultListableBeanFactory()
            reg.registerBeanDefinition('transactionManager',
                    new RootBeanDefinition(ChainedTransactionManagerTests.TestPlatformTransactionManager))
            registerInstanceFactoryBean(reg, 'transactionManager_beta', PlatformTransactionManager,
                    '#{fakeDatastore.transactionManager}', true)
            startLatch.await(5, TimeUnit.SECONDS)
            postProcessor.postProcessBeanDefinitionRegistry(reg)
            reg
        })
        startLatch.countDown()
        def registryA = futureA.get(10, TimeUnit.SECONDS)
        def registryB = futureB.get(10, TimeUnit.SECONDS)

        and: 'a third registry with only a primary transaction manager is processed sequentially with the same post-processor'
        def registryC = new DefaultListableBeanFactory()
        registryC.registerBeanDefinition('transactionManager',
                new RootBeanDefinition(ChainedTransactionManagerTests.TestPlatformTransactionManager))
        postProcessor.postProcessBeanDefinitionRegistry(registryC)

        then: 'each registry reflects only its own transaction managers'
        registryA.getBeanDefinition('transactionManager')
                .constructorArgumentValues.getIndexedArgumentValue(0, List).value*.beanName ==
                ['$primaryTransactionManager', 'transactionManager_alpha']
        registryB.getBeanDefinition('transactionManager')
                .constructorArgumentValues.getIndexedArgumentValue(0, List).value*.beanName ==
                ['$primaryTransactionManager', 'transactionManager_beta']
        registryC.getBeanDefinition('transactionManager').beanClassName ==
                ChainedTransactionManagerTests.TestPlatformTransactionManager.name
        !registryC.containsBeanDefinition('$primaryTransactionManager')

        cleanup:
        executor.shutdownNow()
    }

    void "respects readOnly, transactional, blacklist, and whitelist filters for InstanceFactoryBean transaction managers"() {
        given:
        def context = new GenericApplicationContext()
        def registry = context.defaultListableBeanFactory
        registry.beanExpressionResolver = new StandardBeanExpressionResolver()
        def config = new PropertySourcesConfig()
        config['dataSources.readOnly.readOnly'] = true
        config['dataSources.nonTx.transactional'] = false

        registry.registerBeanDefinition('fakeDatastore', new RootBeanDefinition(Object, {
            [
                writable: new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_writable'),
                readOnly: new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_readOnly'),
                nonTx: new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_nonTx'),
                blacklisted: new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_blacklisted')
            ]
        }))
        registry.registerBeanDefinition('transactionManager',
                new RootBeanDefinition(ChainedTransactionManagerTests.TestPlatformTransactionManager, {
                    new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager')
                }))
        registerInstanceFactoryBean(registry, 'transactionManager_writable', PlatformTransactionManager,
                '#{fakeDatastore["writable"]}', true)
        registerInstanceFactoryBean(registry, 'transactionManager_readOnly', PlatformTransactionManager,
                '#{fakeDatastore["readOnly"]}', true)
        registerInstanceFactoryBean(registry, 'transactionManager_nonTx', PlatformTransactionManager,
                '#{fakeDatastore["nonTx"]}', true)
        registerInstanceFactoryBean(registry, 'transactionManager_blacklisted', PlatformTransactionManager,
                '#{fakeDatastore["blacklisted"]}', true)

        def postProcessor = new ChainedTransactionManagerPostProcessor(
                config, 'transactionManager|transactionManager_(writable|readOnly|nonTx|blacklisted)', 'transactionManager_blacklisted')

        registerInstanceFactoryBean(registry, 'transactionManager_unwhitelisted', PlatformTransactionManager,
                '#{fakeDatastore["writable"]}', true)

        when:
        postProcessor.postProcessBeanDefinitionRegistry(registry)
        context.refresh()
        def transactionManager = context.getBean('transactionManager')

        then:
        transactionManager instanceof ChainedTransactionManager
        transactionManager.transactionManagers*.name == ['transactionManager', 'transactionManager_writable']

        cleanup:
        context.close()
    }

    void "does not register ChainedTransactionManager when only readOnly secondary InstanceFactoryBean datasource exists"() {
        given:
        def registry = new DefaultListableBeanFactory()
        def config = new PropertySourcesConfig()
        config['dataSources.readOnly.readOnly'] = true
        registry.registerBeanDefinition('transactionManager',
                new RootBeanDefinition(ChainedTransactionManagerTests.TestPlatformTransactionManager))
        registerInstanceFactoryBean(registry, 'transactionManager_readOnly', PlatformTransactionManager,
                '#{fakeDatastore.transactionManager}', true)

        when:
        new ChainedTransactionManagerPostProcessor(config).postProcessBeanDefinitionRegistry(registry)

        then:
        registry.getBeanDefinition('transactionManager').beanClassName ==
                ChainedTransactionManagerTests.TestPlatformTransactionManager.name
        !registry.containsBeanDefinition('$primaryTransactionManager')
    }

    void "does not wrap primary transactionManager when it is already JtaTransactionManager or ChainedTransactionManager via InstanceFactoryBean"() {
        given:
        def registry = new DefaultListableBeanFactory()
        registerInstanceFactoryBean(registry, 'transactionManager', primaryType, '#{fakeDatastore.primary}', true)
        registerInstanceFactoryBean(registry, 'transactionManager_secondary', PlatformTransactionManager,
                '#{fakeDatastore.secondary}', true)

        when:
        new ChainedTransactionManagerPostProcessor(new PropertySourcesConfig())
                .postProcessBeanDefinitionRegistry(registry)

        then:
        !registry.containsBeanDefinition('$primaryTransactionManager')
        registry.getBeanDefinition('transactionManager').beanClassName == InstanceFactoryBean.name

        where:
        primaryType << [JtaTransactionManager, ChainedTransactionManager]
    }

    private static RootBeanDefinition registerInstanceFactoryBean(
            DefaultListableBeanFactory registry,
            String beanName,
            Class<?> objectType,
            String spelExpression,
            boolean setObjectTypeAttribute) {
        def bd = new RootBeanDefinition()
        bd.setTargetType(ResolvableType.forClassWithGenerics(InstanceFactoryBean, objectType))
        bd.setBeanClass(InstanceFactoryBean)
        def args = new ConstructorArgumentValues()
        args.addGenericArgumentValue(spelExpression)
        bd.setConstructorArgumentValues(args)
        if (setObjectTypeAttribute) {
            bd.setAttribute(FactoryBean.OBJECT_TYPE_ATTRIBUTE, objectType)
        }
        registry.registerBeanDefinition(beanName, bd)
        bd
    }

    static class DefaultSingletonTmFactoryBean implements FactoryBean<PlatformTransactionManager> {
        static boolean instantiated = false

        DefaultSingletonTmFactoryBean() {
            instantiated = true
        }

        @Override
        PlatformTransactionManager getObject() {
            new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_custom')
        }

        @Override
        Class<?> getObjectType() {
            PlatformTransactionManager
        }
    }

    static class PrototypeTmFactoryBean implements FactoryBean<PlatformTransactionManager> {
        static boolean instantiated = false

        PrototypeTmFactoryBean() {
            instantiated = true
        }

        @Override
        PlatformTransactionManager getObject() {
            new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_protoFactory')
        }

        @Override
        Class<?> getObjectType() {
            PlatformTransactionManager
        }

        @Override
        boolean isSingleton() {
            false
        }
    }

    static class PrototypeInstanceFactoryBean<T> extends InstanceFactoryBean<T> {
        static boolean instantiated = false

        PrototypeInstanceFactoryBean() {
            instantiated = true
        }

        @Override
        boolean isSingleton() {
            false
        }
    }

    static class PrototypeSmartTmFactoryBean implements SmartFactoryBean<PlatformTransactionManager> {
        static boolean instantiated = false

        PrototypeSmartTmFactoryBean() {
            instantiated = true
        }

        @Override
        PlatformTransactionManager getObject() {
            new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_protoSmart')
        }

        @Override
        Class<?> getObjectType() {
            PlatformTransactionManager
        }

        @Override
        boolean isPrototype() {
            true
        }
    }

    static class ConfigurableAbstractTmFactoryBean extends AbstractFactoryBean<PlatformTransactionManager> {
        static boolean instantiated = false

        ConfigurableAbstractTmFactoryBean() {
            instantiated = true
            setSingleton(false)
        }

        @Override
        Class<?> getObjectType() {
            PlatformTransactionManager
        }

        @Override
        protected PlatformTransactionManager createInstance() {
            new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_abstractFactory')
        }
    }

    static class FactoryMethodConfig {
        FactoryBean<PlatformTransactionManager> transactionManager_fromMethod() {
            new PrototypeTmFactoryBean()
        }
    }

    static class FakeDatastore {
        PlatformTransactionManager transactionManager
        DataSource dataSource
    }

    static class NonSingletonDefaultTmFactoryBeanSubclass extends DefaultSingletonTmFactoryBean {
        @Override
        boolean isSingleton() {
            false
        }
    }

    static class AlreadyInstantiatedSingletonTmFactoryBean implements FactoryBean<PlatformTransactionManager> {
        static boolean productCreated = false

        @Override
        PlatformTransactionManager getObject() {
            productCreated = true
            new ChainedTransactionManagerTests.TestPlatformTransactionManager('transactionManager_instantiated')
        }

        @Override
        Class<?> getObjectType() {
            PlatformTransactionManager
        }

        @Override
        boolean isSingleton() {
            true
        }
    }
}
