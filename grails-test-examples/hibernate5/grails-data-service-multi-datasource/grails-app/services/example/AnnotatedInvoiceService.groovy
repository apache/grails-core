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

package example

import grails.gorm.services.Query
import grails.gorm.services.Service
import grails.gorm.services.Where
import grails.gorm.transactions.ReadOnly
import grails.gorm.transactions.Transactional

/**
 * Abstract data service whose methods have an annotation of their own that names no connection.
 */
@Service(Invoice)
@Transactional(connection = 'secondary')
abstract class AnnotatedInvoiceService {

    @Transactional
    abstract Invoice save(Invoice invoice)

    @Transactional
    abstract Invoice saveInvoice(String code, Integer amount)

    @Transactional
    abstract Invoice update(Serializable id, String code)

    @Transactional
    @Query("update ${Invoice i} set $i.code = $newCode where $i.code = $code")
    abstract Number updateCode(String code, String newCode)

    @Transactional
    abstract Invoice deleteInvoice(Serializable id)

    @Transactional
    abstract Number deleteByCode(String code)

    @ReadOnly
    abstract Invoice get(Serializable id)

    @ReadOnly
    abstract Invoice findByCode(String code)

    @ReadOnly
    abstract List<Invoice> list()

    @ReadOnly
    @Where({ code == wanted })
    abstract Invoice findWanted(String wanted)

    @ReadOnly
    @Query("from ${Invoice i} where $i.code = $code")
    abstract Invoice findByQuery(String code)
}
