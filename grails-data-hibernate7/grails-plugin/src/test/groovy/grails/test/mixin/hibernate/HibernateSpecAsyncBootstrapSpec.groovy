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
package grails.test.mixin.hibernate

import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.service.spi.ServiceRegistryImplementor

import grails.gorm.annotation.Entity
import grails.test.hibernate.HibernateSpec
import org.grails.orm.hibernate.cfg.BackgroundSessionFactory

/**
 * {@link HibernateSpec} with {@code hibernate.asyncBootstrap} on, where the session factory bean is the proxy
 * that waits for the build rather than a {@code SessionFactoryImpl}.
 */
class HibernateSpecAsyncBootstrapSpec extends HibernateSpec {

    @Override
    List<Class> getDomainClasses() { [AsyncBootstrapWidget] }

    @Override
    Map<String, Object> getConfiguration() {
        super.getConfiguration() + ['grails.gorm.hibernate.asyncBootstrap': true] as Map<String, Object>
    }

    void "the session factory is built on another thread"() {
        expect:
        BackgroundSessionFactory.of(sessionFactory) != null
    }

    void "the service registry is that of the session factory"() {
        when:
        ServiceRegistryImplementor registry = getServiceRegistry()

        then:
        registry != null
        registry.is(sessionFactory.unwrap(SessionFactoryImplementor).serviceRegistry)
    }

    void "a metadata collector can be built"() {
        expect:
        collector != null
    }
}

@Entity
class AsyncBootstrapWidget {
    String name
}
