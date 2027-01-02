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
import grails.gorm.transactions.Transactional

/**
 * Abstract data service whose methods have no annotation of their own.
 */
@Service(Invoice)
@Transactional(connection = 'secondary')
abstract class PlainInvoiceService {

    abstract Invoice save(Invoice invoice)

    abstract Invoice saveInvoice(String code, Integer amount)

    abstract Invoice update(Serializable id, String code)

    @Query("update ${Invoice i} set $i.code = $newCode where $i.code = $code")
    abstract Number updateCode(String code, String newCode)

    abstract Invoice deleteInvoice(Serializable id)

    abstract Number deleteByCode(String code)

    abstract Invoice get(Serializable id)

    abstract Invoice findByCode(String code)

    abstract List<Invoice> list()

    @Where({ code == wanted })
    abstract Invoice findWanted(String wanted)

    @Query("from ${Invoice i} where $i.code = $code")
    abstract Invoice findByQuery(String code)
}
