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

import org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup
import org.springframework.context.ConfigurableApplicationContext

import grails.boot.GrailsApp
import grails.boot.config.GrailsAutoConfiguration

class Application extends GrailsAutoConfiguration {

    /**
     * With {@code --aot-startup-check} the application starts with its start recorded, checks what the settings of
     * the faster startup did (see {@link StartupSettingsCheck}), and exits. The build runs it that way against the
     * packaged jar with {@code spring.aot.enabled=true}, once with none of the settings and once with all of them.
     */
    static void main(String[] args) {
        if (!args.contains('--aot-startup-check')) {
            GrailsApp.run(Application, args)
            return
        }

        BufferingApplicationStartup startup = new BufferingApplicationStartup(50_000)
        GrailsApp application = new GrailsApp(Application)
        application.applicationStartup = startup
        ConfigurableApplicationContext context = application.run(args)
        try {
            new StartupSettingsCheck(context, startup).check()
        }
        finally {
            context.close()
        }
        System.exit(0)
    }
}
