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
package org.grails.web.binding.bindable

import grails.persistence.Entity
import grails.validation.Validateable

/**
 * Classes whose constraints cannot all be evaluated: each references a shared constraint the configuration does not
 * define, or runs a constraints block that fails.
 */
class BcUnresolvedSharedCommand implements Validateable {
    String name
    String secret
    String code

    static constraints = {
        name shared: 'bcNotConfigured'
        secret bindable: false
        code bindable: true
    }
}

class BcUnresolvedSharedSubCommand extends BcUnresolvedSharedCommand {
    String extra

    static constraints = {
        extra bindable: false
    }
}

class BcUnresolvedSharedPogo {
    String name
    String secret
    String code

    static constraints = {
        name shared: 'bcNotConfigured'
        secret bindable: false
        code bindable: true
    }
}

@Entity
class BcUnresolvedSharedDomain {
    String name
    String secret
    String code

    static constraints = {
        name shared: 'bcNotConfigured'
        secret bindable: false
        code bindable: true
    }
}

class BcUnresolvedSharedLogged {
    String name
    String secret

    static constraints = {
        name shared: 'bcNotConfigured'
        secret bindable: false
    }
}

class BcBrokenBlockPogo {
    String name
    String secret

    static constraints = {
        secret bindable: false
        throw new IllegalStateException('constraints block failed')
    }
}
