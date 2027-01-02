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
package eventlisteners;

import org.springframework.context.event.EventListener;

/**
 * A listener declared as a default method of an interface, written in Java so that the method is a default method of
 * the interface in the class file.
 */
public interface DefaultMethodListening {

    String getBeanName();

    @EventListener
    default void onPingFromDefaultMethod(Ping ping) {
        Calls.record(getBeanName(), "onPingFromDefaultMethod");
    }
}
