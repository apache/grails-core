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
package grails.boot.config.scanorder

import grails.boot.config.GrailsAutoConfiguration
import grails.persistence.Entity

/**
 * An application whose package holds nothing but the classes in this file, so what a scan of it finds,
 * and in what order, is known. The classes a scan finds are the top-level ones with a Grails annotation.
 */
class ScanOrderApplication extends GrailsAutoConfiguration {
}

/** The same application, scanning the whole classpath rather than only its own classes. */
class BroadScanOrderApplication extends GrailsAutoConfiguration {

    @Override
    protected boolean limitScanningToApplication() {
        false
    }
}

@Entity
class Alpha {
}

@Entity
class Bravo {
}

@Entity
class Charlie {
}

@Entity
class Delta {
}

@Entity
class Echo {
}

@Entity
class Foxtrot {
}

@Entity
class Golf {
}

@Entity
class Hotel {
}
