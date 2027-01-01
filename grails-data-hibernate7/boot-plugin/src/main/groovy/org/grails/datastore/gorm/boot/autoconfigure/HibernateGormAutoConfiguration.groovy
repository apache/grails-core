/* Copyright (C) 2014 SpringSource
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.grails.datastore.gorm.boot.autoconfigure

import java.beans.Introspector

import javax.sql.DataSource

import groovy.transform.CompileStatic

import org.hibernate.SessionFactory

import org.springframework.beans.BeansException
import org.springframework.beans.factory.BeanFactory
import org.springframework.beans.factory.BeanFactoryAware
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.boot.autoconfigure.AutoConfigurationPackages
import org.springframework.boot.autoconfigure.AutoConfigureAfter
import org.springframework.boot.autoconfigure.AutoConfigureBefore
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration
import org.springframework.context.ApplicationContext
import org.springframework.context.ApplicationContextAware
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.PlatformTransactionManager

import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.DefaultAutoTimestampEventListenerFactory
import org.grails.datastore.gorm.utils.ClasspathEntityScanner
import org.grails.datastore.mapping.services.Service
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.HibernateMappingContextConfiguration
import org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory

/**
 * Auto configuration for GORM for Hibernate
 *
 * <p>It backs off when the context already has a {@link HibernateDatastore}, such as the one the GORM for Hibernate
 * plugin registers in a Grails application, whose auto-configuration is read before this one.</p>
 *
 * <p>The datastore is given the {@code hibernateAutoTimestampEventListenerFactory} bean, which creates the
 * auto-timestamp listener of each of its data sources: the application's bean of that name, or a
 * {@link DefaultAutoTimestampEventListenerFactory} when it declares none.</p>
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@CompileStatic
@Configuration
@ConditionalOnClass(HibernateMappingContextConfiguration)
@ConditionalOnBean(DataSource)
@ConditionalOnMissingBean(HibernateDatastore)
@AutoConfigureAfter(value = [DataSourceAutoConfiguration], name = ['org.grails.plugin.hibernate.HibernateDatastoreAutoConfiguration'])
@AutoConfigureBefore([HibernateJpaAutoConfiguration])
class HibernateGormAutoConfiguration implements ApplicationContextAware,BeanFactoryAware {

    BeanFactory beanFactory

    @Autowired(required = false)
    DataSource dataSource

    ConfigurableApplicationContext applicationContext

    /**
     * The factory of the auto-timestamp listeners of the datastore, unless the application declares a bean of this
     * name.
     *
     * @since 10.0
     */
    @Bean
    @ConditionalOnMissingBean(name = 'hibernateAutoTimestampEventListenerFactory')
    DefaultAutoTimestampEventListenerFactory hibernateAutoTimestampEventListenerFactory() {
        new DefaultAutoTimestampEventListenerFactory()
    }

    @Bean
    HibernateDatastore hibernateDatastore(
            @Qualifier('hibernateAutoTimestampEventListenerFactory') AutoTimestampEventListenerFactory autoTimestampEventListenerFactory) {
        List<String> packageNames = AutoConfigurationPackages.get(this.beanFactory)
        List<Package> packages = []
        ClassLoader classLoader = getClass().getClassLoader()
        for (name in packageNames) {
            Package pkg = Package.getPackage(name)
            if (pkg == null) {
                pkg = classLoader.getDefinedPackage(name)
            }
            if (pkg != null) {
                packages.add(pkg)
            }
        }

        ConfigurableListableBeanFactory beanFactory = applicationContext.beanFactory
        Class[] classes = new ClasspathEntityScanner().scan(packages as Package[])
        HibernateDatastore datastore
        if (dataSource == null) {
            datastore = new HibernateDatastore(
                    applicationContext.getEnvironment(),
                    new HibernateConnectionSourceFactory(classes),
                    new ConfigurableApplicationContextEventPublisher(applicationContext),
                    autoTimestampEventListenerFactory
            )
            beanFactory.registerSingleton('dataSource', datastore.getDataSource())
        }
        else {
            datastore = new HibernateDatastore(
                    dataSource,
                    applicationContext.getEnvironment(),
                    new ConfigurableApplicationContextEventPublisher(applicationContext),
                    autoTimestampEventListenerFactory,
                    classes
            )
        }

        for (Service service in datastore.getServices()) {
            Class serviceClass = service.getClass()
            grails.gorm.services.Service ann = serviceClass.getAnnotation(grails.gorm.services.Service)
            String serviceName = ann?.name()
            if (serviceName == null) {
                serviceName = Introspector.decapitalize(serviceClass.simpleName)
            }
            if (!applicationContext.containsBean(serviceName)) {
                applicationContext.beanFactory.registerSingleton(
                    serviceName,
                    service
                )
            }
        }
        return datastore
    }

    @Bean
    SessionFactory sessionFactory(@Qualifier('hibernateDatastore') HibernateDatastore hibernateDatastore) {
        hibernateDatastore.getSessionFactory()
    }

    @Bean
    PlatformTransactionManager hibernateTransactionManager(@Qualifier('hibernateDatastore') HibernateDatastore hibernateDatastore) {
        hibernateDatastore.getTransactionManager()
    }

    @Override
    void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        if (!(applicationContext instanceof ConfigurableApplicationContext)) {
            throw new IllegalArgumentException('HibernateGormAutoConfiguration requires an instance of ConfigurableApplicationContext')
        }
        this.applicationContext = (ConfigurableApplicationContext) applicationContext
    }
}
