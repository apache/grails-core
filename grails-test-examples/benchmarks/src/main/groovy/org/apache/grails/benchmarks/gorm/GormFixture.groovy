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
package org.apache.grails.benchmarks.gorm

import groovy.transform.CompileStatic

import org.hibernate.Session

import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.TransactionTemplate

import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings

@CompileStatic
class GormFixture implements AutoCloseable {

    private final HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
            (Settings.SETTING_DB_CREATE): 'create-drop',
            'dataSource.url': 'jdbc:h2:mem:benchmark;DB_CLOSE_DELAY=-1',
            'dataSource.pooled': false,
            'hibernate.cache.use_second_level_cache': false
    ]), BenchmarkBook)
    private TransactionStatus transaction
    private final List<Long> ids = []
    Session session

    void seed(int rows) {
        new TransactionTemplate(datastore.transactionManager).executeWithoutResult {
            for (int i = 1; i <= rows; i++) {
                BenchmarkBook book = insert(i)
                ids.add(book.id)
            }
        }
        begin()
    }

    void begin() {
        transaction = datastore.transactionManager.getTransaction(null)
        session = datastore.sessionFactory.currentSession
    }

    void rollback() {
        datastore.transactionManager.rollback(transaction)
    }

    static BenchmarkBook insert(int pages) {
        new BenchmarkBook(title: 'Grails', author: 'Ada', pages: pages, published: true)
                .save(validate: false, failOnError: true)
    }

    List<BenchmarkBook> getById() {
        List<BenchmarkBook> books = new ArrayList<>(ids.size())
        for (Long id : ids) {
            books.add(BenchmarkBook.get(id))
        }
        books
    }

    static List<BenchmarkBook> list() {
        BenchmarkBook.list()
    }

    static List<BenchmarkBook> hql() {
        BenchmarkBook.executeQuery('from BenchmarkBook b where b.pages >= :pages', [pages: 1])
    }

    @Override
    void close() {
        try {
            if (transaction != null && !transaction.completed) {
                rollback()
            }
        } finally {
            datastore.close()
        }
    }
}
