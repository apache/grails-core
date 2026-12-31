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
package org.grails.orm.hibernate

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

import jakarta.persistence.criteria.JoinType
import org.hibernate.Session
import spock.lang.Specification

import grails.orm.HibernateCriteriaBuilder
import org.grails.orm.hibernate.cfg.GrailsHibernateUtil
import org.grails.orm.hibernate.cfg.IdentityEnumType
import org.grails.orm.hibernate.cfg.domainbinding.binder.GrailsDomainBinder
import org.grails.orm.hibernate.cfg.domainbinding.binder.RootPersistentClassCommonValuesBinder
import org.grails.orm.hibernate.cfg.domainbinding.collectionType.CollectionHolder
import org.grails.orm.hibernate.cfg.domainbinding.util.BackticksRemover
import org.grails.orm.hibernate.cfg.domainbinding.util.NamingStrategyProvider
import org.grails.orm.hibernate.query.HibernateAlias
import org.grails.orm.hibernate.query.HibernateQuery
import org.grails.orm.hibernate.query.HqlQueryContext
import org.grails.orm.hibernate.query.QueryParameters
import org.grails.orm.hibernate.query.QuerySettings
import org.grails.orm.hibernate.support.ClosureEventTriggeringInterceptor
import org.grails.orm.hibernate.support.hibernate7.HibernateCallback
import org.grails.orm.hibernate.support.hibernate7.HibernateOperations
import org.grails.orm.hibernate.support.hibernate7.SessionFactoryUtils
import org.grails.orm.hibernate.support.hibernate7.support.OpenSessionInViewInterceptor

/**
 * Pins the API that Java callers saw before the Hibernate 7 modules were converted to Groovy. A Groovy
 * {@code static final} without {@code public} is a property, so these constants stopped being readable as
 * {@code Type.CONSTANT} from Java.
 */
class JavaFacingApiSpec extends Specification {

    void '#name of #type.simpleName is a public static final field'() {
        when:
        Field field = type.getField(name)

        then:
        Modifier.isPublic(field.modifiers)
        Modifier.isStatic(field.modifiers)
        Modifier.isFinal(field.modifiers)

        where:
        type                                    | name
        HibernateCriteriaBuilder                | 'ALIAS_SEPARATOR'
        HibernateCriteriaBuilder                | 'BOOLEAN'
        HibernateCriteriaBuilder                | 'SERIALIZABLE'
        GrailsHibernateUtil                     | 'ARGUMENT_MAX'
        GrailsHibernateUtil                     | 'ORDER_DESC'
        IdentityEnumType                        | 'ENUM_ID_ACCESSOR'
        IdentityEnumType                        | 'PARAM_ENUM_CLASS'
        BackticksRemover                        | 'BACKTICK'
        ClosureEventTriggeringInterceptor       | 'BEFORE_INSERT_EVENT'
        ClosureEventTriggeringInterceptor       | 'ONLOAD_SAVE'
        RootPersistentClassCommonValuesBinder   | 'LOG'
        SessionFactoryUtils                     | 'SESSION_SYNCHRONIZATION_ORDER'
        OpenSessionInViewInterceptor            | 'PARTICIPATE_SUFFIX'
    }

    void 'every SQL type constant of the criteria builder is a public static final field'() {
        expect:
        ['BIG_DECIMAL', 'BINARY', 'BLOB', 'CLOB', 'DATE', 'TEXT', 'TIMESTAMP', 'URL', 'YES_NO'].every {
            int modifiers = HibernateCriteriaBuilder.getField(it).modifiers
            Modifier.isPublic(modifiers) && Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers)
        }
    }

    void 'every deprecated query argument constant of GrailsHibernateUtil is a public field'() {
        when:
        List<Field> constants = GrailsHibernateUtil.declaredFields.findAll {
            it.name.startsWith('ARGUMENT_') || it.name.startsWith('ORDER_')
        }

        then:
        !constants.isEmpty()
        constants.every { Modifier.isPublic(it.modifiers) && Modifier.isStatic(it.modifiers) }
        GrailsHibernateUtil.getField('ARGUMENT_MAX').get(null) == 'max'
    }

    void 'the two argument HibernateAlias constructor joins with INNER'() {
        when:
        HibernateAlias alias = HibernateAlias.getConstructor(String, String).newInstance('face', 'f')

        then:
        alias.path() == 'face'
        alias.alias() == 'f'
        alias.joinType() == JoinType.INNER
    }

    void 'CollectionHolder stays a record'() {
        expect:
        CollectionHolder.isRecord()
        CollectionHolder.recordComponents*.name == ['map']
    }

    void '#type.simpleName configureNamingStrategy keeps declaring its checked exceptions'() {
        when:
        List<Class<?>> declared = type.getMethod('configureNamingStrategy', String, Object).exceptionTypes as List

        then:
        declared.containsAll([ClassNotFoundException, InstantiationException, IllegalAccessException])

        where:
        type << [GrailsDomainBinder, NamingStrategyProvider]
    }

    void '#method of #type.simpleName keeps its Nullable result'() {
        when:
        List<String> annotations = type.getMethod(method, parameters as Class[]).annotatedReturnType.annotations*.annotationType()*.name

        then:
        annotations.contains('org.jspecify.annotations.Nullable')

        where:
        type                | method           | parameters
        HibernateCallback   | 'doInHibernate'  | [Session]
        HibernateOperations | 'execute'        | [HibernateCallback]
        HibernateOperations | 'get'            | [Class, Serializable]
        HibernateOperations | 'get'            | [String, Serializable]
    }

    void '#type.simpleName has only the public constructors it had in Java'() {
        expect:
        type.constructors.collect { it.parameterTypes as List }.toSet() == signatures.toSet()

        where:
        type                     | signatures
        QueryParameters          | [[Map, List]]
        QueryParameters.Expanded | [[String, QueryParameters]]
        QuerySettings            | [[Map, Map]]
        HqlQueryContext          | [[String, Class, QueryParameters, QuerySettings, boolean, boolean],
                                    [String, Class, Map, List, Map, Map, boolean, boolean]]
    }

    void '#method of #type.simpleName stays package private'() {
        when:
        List<Method> methods = type.declaredMethods.findAll { it.name == method && !it.synthetic }

        then:
        !methods.isEmpty()
        methods.every {
            !Modifier.isPublic(it.modifiers) && !Modifier.isProtected(it.modifiers) && !Modifier.isPrivate(it.modifiers)
        }

        where:
        type                    | method
        HibernateQuery          | 'isBag'
        HibernateQuery          | 'isComparedAsStatement'
        HibernateQuery          | 'isCriteriaQueryBlock'
        HibernateQuery          | 'getClearedOrders'
        HibernateQuery          | 'collectEntityGraphCollections'
        HibernateCriteriaBuilder | 'resetQueryState'
        GrailsHibernateTemplate | 'prepareQuery'
        GrailsHibernateTemplate | 'prepareCriteria'
    }
}
