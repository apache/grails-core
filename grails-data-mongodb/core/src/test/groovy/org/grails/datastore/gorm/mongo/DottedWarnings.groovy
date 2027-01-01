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
package org.grails.datastore.gorm.mongo

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.grails.datastore.bson.query.BsonQuery
import org.slf4j.LoggerFactory

/**
 * What {@code BsonQuery} logs at warn level while a query runs, beside what the query returns.
 */
class DottedWarnings {

    List<String> messages
    Object result

    static DottedWarnings during(Closure<?> query) {
        Logger logger = (Logger) LoggerFactory.getLogger(BsonQuery)
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        logger.addAppender(appender)
        try {
            Object result = query.call()
            new DottedWarnings(result: result, messages: appender.list.findAll { it.level == Level.WARN }*.formattedMessage)
        }
        finally {
            logger.detachAppender(appender)
        }
    }
}
