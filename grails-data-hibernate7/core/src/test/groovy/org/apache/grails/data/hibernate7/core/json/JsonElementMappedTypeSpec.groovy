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
package org.apache.grails.data.hibernate7.core.json

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import org.grails.web.json.JSONObject
import spock.lang.Specification

/**
 * A JSON type of Grails whose mapping names another type than {@code json} is not stored as JSON. What it is stored as
 * instead differs between the datastores: Hibernate 5 does not store it, the in-memory datastore keeps the object, and
 * Hibernate 7, as this specification pins, binds it as a map of an association and cannot start.
 */
class JsonElementMappedTypeSpec extends Specification {

    void "a JSONObject property whose mapping names the type text stops the datastore from starting"() {
        when:
        new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'dataSource.url': 'jdbc:h2:mem:jsonElementMappedTypeSpec;LOCK_TIMEOUT=10000'
        ), H7JsonTextMappedDocument).close()

        then:
        RuntimeException e = thrown()
        rootCause(e) instanceof NullPointerException
    }

    private static Throwable rootCause(Throwable throwable) {
        Throwable cause = throwable
        while (cause.cause != null && cause.cause != cause) {
            cause = cause.cause
        }
        cause
    }
}

@Entity
class H7JsonTextMappedDocument {
    String name
    JSONObject textDoc

    static mapping = {
        textDoc type: 'text'
    }
    static constraints = {
        textDoc nullable: true
    }
}
