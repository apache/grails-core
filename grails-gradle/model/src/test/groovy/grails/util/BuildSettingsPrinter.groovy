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
package grails.util

/**
 * Prints what {@link BuildSettings} resolves when it loads, for {@code BuildSettingsSpec} to run in a JVM of its own.
 */
class BuildSettingsPrinter {

    static void main(String[] args) {
        println "BASE_DIR=${BuildSettings.BASE_DIR.canonicalPath}"
        println "GRAILS_APP_DIR_PRESENT=${BuildSettings.GRAILS_APP_DIR_PRESENT}"
        println "CLASSES_DIR=${BuildSettings.CLASSES_DIR?.canonicalPath}"
        println "TARGET_DIR=${BuildSettings.TARGET_DIR?.canonicalPath}"
        println "RESOURCES_DIR=${BuildSettings.RESOURCES_DIR?.canonicalPath}"
        println "BUILD_RESOURCES_PATH=${BuildSettings.BUILD_RESOURCES_PATH}"
        if ('devtools' in args) {
            println "DEVTOOLS_RESTART=${Environment.isDevtoolsRestart()}"
        }
    }
}
