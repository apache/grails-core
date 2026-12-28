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
package nativei18n.plugin

/**
 * Calls a method of its own without static compilation, so the call is resolved reflectively. An image keeps the
 * method only if the plugin's classes were registered, and nothing here is a closure or a bean, which the framework
 * registers for other reasons.
 */
class DynamicGreeter {

    String greet(String name) {
        decorate(name)
    }

    private static String decorate(String name) {
        "hello ${name}, from a dynamic call in the plugin"
    }
}
