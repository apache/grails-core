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
package aotstartup

import org.springframework.context.event.EventListener

/**
 * Lists the books, which the update on start of the database migration plugin inserted, and listens for the event
 * the check publishes: without the AOT processing, grails.spring.eventListeners.preCheck would leave this listener
 * out, as it leaves out the listeners of every controller.
 */
class BookController {

    def index() {
        render "books: ${Book.list(sort: 'title')*.title.join(', ')}"
    }

    @EventListener
    void onCheck(CheckEvent event) {
        event.receivedBy << 'controller'
    }
}
