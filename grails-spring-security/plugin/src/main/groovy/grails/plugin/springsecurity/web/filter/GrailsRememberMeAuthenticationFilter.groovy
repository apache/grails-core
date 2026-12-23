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
package grails.plugin.springsecurity.web.filter

import groovy.transform.CompileStatic

import jakarta.servlet.FilterChain
import jakarta.servlet.ServletException
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse

import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.core.Authentication
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.authentication.AuthenticationSuccessHandler
import org.springframework.security.web.authentication.RememberMeServices
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationFilter
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy
import org.springframework.security.web.savedrequest.RequestCache
import org.springframework.util.Assert

import grails.plugin.springsecurity.SpringSecurityUtils

/**
 * Stores a SavedRequest so remember-me autologin gets redirected to requested url.
 *
 * <p>Spring Security's filter hands every request that logs in through remember-me to the authentication success handler,
 * which redirects, and then does not run the rest of the filter chain. That suits a page that is fetched with a GET. A
 * request that carries data (POST, PUT, PATCH, DELETE), or one that comes from Ajax, would be turned into a GET, or into the
 * Ajax success url, and its action would never run. So the success handler is kept here and used only for a GET that is
 * not an Ajax call, and not the request for the login form; any other request goes on down the filter chain as the remembered user.</p>
 *
 * @author Burt Beckwith
 */
@CompileStatic
class GrailsRememberMeAuthenticationFilter extends RememberMeAuthenticationFilter {

    protected RequestCache requestCache

    /** Dependency injection for createSessionOnSuccess. */
    boolean createSessionOnSuccess = true

    /** Dependency injection for the url of the login form, the page a user who is not fully authenticated is sent to. */
    String loginFormUrl

    private AuthenticationSuccessHandler redirectHandler

    /** The request attribute that holds the authentication of a remember-me login made by this request. */
    private static final String LOGIN = GrailsRememberMeAuthenticationFilter.name + '.LOGIN'

    GrailsRememberMeAuthenticationFilter(AuthenticationManager authenticationManager, RememberMeServices rememberMeServices,
                                         RequestCache requestCache) {
        super(authenticationManager, rememberMeServices)
        this.requestCache = requestCache
        sessionAuthenticationStrategy = new NullAuthenticatedSessionStrategy()
    }

    /**
     * Kept in this filter and not handed to Spring Security's, which would redirect every request that logs in and stop the chain.
     */
    @Override
    void setAuthenticationSuccessHandler(AuthenticationSuccessHandler successHandler) {
        Assert.notNull(successHandler, 'successHandler cannot be null')
        this.redirectHandler = successHandler
    }

    /**
     * Spring Security calls this strategy for a remember-me login that succeeded, and for no other, before the methods
     * that a subclass can override. The login is noted there, for the success handler.
     */
    @Override
    void setSessionAuthenticationStrategy(SessionAuthenticationStrategy sessionStrategy) {
        Assert.notNull(sessionStrategy, 'sessionStrategy cannot be null')
        super.setSessionAuthenticationStrategy({ Authentication authentication, HttpServletRequest request, HttpServletResponse response ->
            sessionStrategy.onAuthentication(authentication, request, response)
            request.setAttribute(LOGIN, authentication)
        } as SessionAuthenticationStrategy)
    }

    @Override
    void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        // a request that is not authenticated yet is logged in by the remember-me cookie inside the call below, which runs
        // onSuccessfulAuthentication (and so the override of a subclass) and then the chain it is given
        super.doFilter(request, response, { ServletRequest filteredRequest, ServletResponse filteredResponse ->
            Authentication loggedIn = (Authentication) filteredRequest.getAttribute(LOGIN)
            filteredRequest.removeAttribute(LOGIN)
            if (loggedIn && redirectHandler && redirects((HttpServletRequest) filteredRequest)) {
                redirect((HttpServletRequest) filteredRequest, (HttpServletResponse) filteredResponse, loggedIn, chain)
            }
            else {
                chain.doFilter(filteredRequest, filteredResponse)
            }
        } as FilterChain)
    }

    /**
     * Calls the success handler, and treats an {@link AuthenticationException} from it as Spring Security's filter does,
     * which calls its handler where it also handles a failed remember-me login.
     */
    private void redirect(HttpServletRequest request, HttpServletResponse response, Authentication loggedIn,
                          FilterChain chain) throws IOException, ServletException {
        try {
            redirectHandler.onAuthenticationSuccess(request, response, loggedIn)
        }
        catch (AuthenticationException e) {
            rememberMeServices.loginFail(request, response)
            onUnsuccessfulAuthentication(request, response, e)
            chain.doFilter(request, response)
        }
    }

    @Override
    protected void onSuccessfulAuthentication(HttpServletRequest request, HttpServletResponse response, Authentication authResult) {
        if (redirects(request)) {
            if (!requestCache.getRequest(request, response)) {
                requestCache.saveRequest request, response
            }
        }

        try {
            if (createSessionOnSuccess) {
                request.session
            }
        }
        catch (IllegalStateException ignored) {
        }
    }

    /**
     * @return whether a request that logs in through remember-me is redirected to the page it asked for: a GET that is not an Ajax
     * call and not the request for the login form. A page that needs a full login sends a remembered user to the login form,
     * where the cookie logs in again; redirecting back to the page from there would bounce between the two.
     */
    private boolean redirects(HttpServletRequest request) {
        'GET' == request.method && !SpringSecurityUtils.isAjax(request) && !LoginFormMatcher.matches(request, loginFormUrl)
    }

    @Override
    void afterPropertiesSet() {
        super.afterPropertiesSet()
        assert requestCache, 'requestCache is required'
    }
}
