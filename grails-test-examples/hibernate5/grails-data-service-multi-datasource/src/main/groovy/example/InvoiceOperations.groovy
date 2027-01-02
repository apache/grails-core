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
import grails.gorm.services.Where

/**
 * Methods that {@link InheritingInvoiceService} inherits. They name no connection.
 */
interface InvoiceOperations {

    Invoice save(Invoice invoice)

    Invoice saveInvoice(String code, Integer amount)

    Invoice update(Serializable id, String code)

    @Query("update ${Invoice i} set $i.code = $newCode where $i.code = $code")
    Number updateCode(String code, String newCode)

    Invoice deleteInvoice(Serializable id)

    Number deleteByCode(String code)

    Invoice get(Serializable id)

    Invoice findByCode(String code)

    List<Invoice> list()

    @Where({ code == wanted })
    Invoice findWanted(String wanted)

    @Query("from ${Invoice i} where $i.code = $code")
    Invoice findByQuery(String code)
}
