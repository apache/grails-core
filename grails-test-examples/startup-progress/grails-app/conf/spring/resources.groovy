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
import org.springframework.core.task.SimpleAsyncTaskExecutor

import startupprogress.PriceCache
import startupprogress.WarmUp

beans = {
    // the executor Spring creates the beans marked for background initialization on, which the Hibernate plugin
    // builds its session factories on too
    bootstrapExecutor(SimpleAsyncTaskExecutor, 'bootstrap-')
    // warms on a thread of its own from when it is created, so the slow beans below are created after it
    priceCache(PriceCache)
    searchIndex(WarmUp) { bean ->
        bean.dependsOn = ['priceCache'] as String[]
    }
    reportCache(WarmUp) { bean ->
        bean.dependsOn = ['priceCache'] as String[]
        // created on the bootstrap executor while the other beans are created
        bean.beanDefinition.backgroundInit = true
    }
    pricingRules(WarmUp) { bean ->
        bean.dependsOn = ['priceCache'] as String[]
    }
}
