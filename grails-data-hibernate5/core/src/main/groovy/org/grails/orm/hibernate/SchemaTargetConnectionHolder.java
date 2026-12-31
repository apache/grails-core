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
package org.grails.orm.hibernate;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;

import javax.sql.DataSource;

import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** A holder for a SCHEMA target whose synchronization ends with the new session. */
final class SchemaTargetConnectionHolder extends ConnectionHolder {
    private final DataSource source;
    private boolean detached;

    SchemaTargetConnectionHolder(DataSource source) {
        // Start empty: DataSourceUtils supplies the target on the first checkout and
        // again after a suspension. Opening an empty new session must not use the pool.
        super(() -> null);
        super.setConnection(null);
        this.source = source;
        setSynchronizedWithTransaction(true);
    }

    void bind() {
        TransactionSynchronizationManager.bindResource(source, this);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void suspend() {
                TransactionSynchronizationManager.unbindResource(source);
                if (!isOpen() && hasConnection()) {
                    DataSourceUtils.releaseConnection(getConnection(), source);
                    setConnection(null);
                }
            }

            @Override
            public void resume() {
                TransactionSynchronizationManager.bindResource(source, SchemaTargetConnectionHolder.this);
            }
        });
    }

    @Override
    public void requested() {
        // DataSourceUtils requests before fetching. For an empty holder, count the
        // borrower in setConnection instead, so a failed checkout owns no reference.
        if (hasConnection()) {
            super.requested();
        }
    }

    @Override
    protected void setConnection(Connection target) {
        super.setConnection(target == null ? null : (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "close":
                            // While bound, Spring releases references. Once detached, both default
                            // and tenant borrowers close this handle, not the pooled connection.
                            if (detached && isOpen()) {
                                released();
                                if (isOpen()) {
                                    return null;
                                }
                            }
                            DataSourceUtils.doCloseConnection(target, source);
                            return null;
                        case "equals":
                            return proxy == args[0];
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        default:
                            try {
                                return method.invoke(target, args);
                            } catch (InvocationTargetException e) {
                                throw e.getTargetException();
                            }
                    }
                }));
        if (target != null) {
            super.requested();
        }
    }

    void detach() {
        detached = true;
        if (!isOpen() && hasConnection()) {
            DataSourceUtils.releaseConnection(getConnection(), source);
        }
    }
}
