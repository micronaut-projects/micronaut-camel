/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.camel.servlet;

import io.micronaut.context.BeanContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.web.router.Router;

import java.util.List;

/**
 * The Micronaut routes that a servlet mapping hides: the container hands their requests to the
 * servlet. Only loaded when the application has the Micronaut router.
 *
 * @author Graeme Rocher
 * @since 1.0.0
 */
@Internal
final class MicronautRoutes {

    // the precedence of the mappings that select a path, as the servlet containers select a servlet
    private static final int NONE = 0;
    private static final int DEFAULT = 1;
    private static final int EXTENSION = 2;
    private static final int PREFIX = 3;
    private static final int EXACT = Integer.MAX_VALUE;

    private MicronautRoutes() {
    }

    /**
     * @param beanContext      The bean context, which has the router
     * @param mapping          The mapping of a servlet, such as {@code /camel/*}
     * @param micronautMapping The mapping of the Micronaut servlet, such as {@code /*}
     * @return The routes, such as {@code /camel/status}, whose requests the container hands to the servlet
     * rather than to the Micronaut servlet
     */
    static List<String> hiddenBy(BeanContext beanContext, String mapping, String micronautMapping) {
        return beanContext.findBean(Router.class)
            .map(router -> router.uriRoutes()
                .map(route -> route.getUriMatchTemplate().toPathString())
                .filter(path -> isHidden(path, mapping, micronautMapping))
                .distinct()
                .toList())
            .orElse(List.of());
    }

    /**
     * @param template         The path template of a route, such as {@code /camel/{id}}
     * @param mapping          The mapping of a servlet: a path prefix ({@code /camel/*}), an extension
     *                         ({@code *.do}), the default servlet ({@code /}) or an exact path
     * @param micronautMapping The mapping of the Micronaut servlet
     * @return Whether the container hands the requests of the route to the servlet rather than to the Micronaut
     * servlet, as far as the literal start of the template tells: an exact path, then the longest path prefix, then
     * an extension, then the default servlet. With the Micronaut servlet mapped to {@code /*}, a path prefix that
     * matches every path, an extension mapping hides no route
     */
    static boolean isHidden(String template, String mapping, String micronautMapping) {
        int variable = template.indexOf('{');
        String literal = variable < 0 ? template : template.substring(0, variable);
        boolean exact = variable < 0;
        int precedence = precedence(literal, exact, mapping);
        return precedence > NONE && precedence > precedence(literal, exact, micronautMapping);
    }

    private static int precedence(String literal, boolean exact, String mapping) {
        if (mapping.endsWith("/*")) {
            String prefix = mapping.substring(0, mapping.length() - 2);
            // the longest path prefix wins
            return literal.equals(prefix) || literal.startsWith(prefix + '/') ? PREFIX + prefix.length() : NONE;
        }
        if (mapping.startsWith("*.")) {
            return exact && literal.endsWith(mapping.substring(1)) ? EXTENSION : NONE;
        }
        if ("/".equals(mapping)) {
            // the requests that no other servlet maps
            return DEFAULT;
        }
        return exact && literal.equals(mapping) ? EXACT : NONE;
    }
}
