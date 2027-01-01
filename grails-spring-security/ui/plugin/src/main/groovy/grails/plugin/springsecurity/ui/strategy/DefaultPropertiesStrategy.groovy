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
package grails.plugin.springsecurity.ui.strategy

import groovy.transform.CompileStatic

import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.transaction.TransactionStatus

import grails.plugin.springsecurity.ui.SpringSecurityUiService

/**
 * @author <a href='mailto:burt@burtbeckwith.com'>Burt Beckwith</a>
 */
@CompileStatic
class DefaultPropertiesStrategy implements PropertiesStrategy {

    private volatile SpringSecurityUiService springSecurityUiService

    // The service is looked up when it is first needed rather than injected: the service is given this strategy as
    // it is created, so a strategy given the service as it is created depends on a bean that depends on it.
    @Autowired(required = false)
    @Qualifier('springSecurityUiService')
    private ObjectProvider<SpringSecurityUiService> springSecurityUiServiceProvider

    /**
     * @return The service this strategy was given, or else the {@code springSecurityUiService} bean, looked up the
     * first time it is asked for
     */
    SpringSecurityUiService getSpringSecurityUiService() {
        SpringSecurityUiService service = springSecurityUiService
        if (service == null && springSecurityUiServiceProvider != null) {
            service = springSecurityUiServiceProvider.getObject()
            springSecurityUiService = service
        }
        return service
    }

    void setSpringSecurityUiService(SpringSecurityUiService springSecurityUiService) {
        this.springSecurityUiService = springSecurityUiService
    }

    Map<Class<?>, Map<String, String>> findClassMappings() {
        getSpringSecurityUiService().findClassMappings()
    }

    def getProperty(instance, String paramName) {
        getSpringSecurityUiService().getProperty instance, paramName
    }

    def setProperties(Map data, instanceOrClass, TransactionStatus transactionStatus) {
        getSpringSecurityUiService().setProperties data, instanceOrClass, transactionStatus
    }

    String paramNameToPropertyName(String paramName, String controllerName) {
        getSpringSecurityUiService().paramNameToPropertyName paramName, controllerName
    }
}
