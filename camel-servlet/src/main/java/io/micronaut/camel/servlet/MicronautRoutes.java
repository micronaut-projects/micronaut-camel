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

    private MicronautRoutes() {
    }

    /**
     * @param beanContext The bean context, which has the router
     * @param mapping     The mapping of a servlet, such as {@code /camel/*}
     * @return The routes, such as {@code /camel/status}, that the mapping hides
     */
    static List<String> hiddenBy(BeanContext beanContext, String mapping) {
        return beanContext.findBean(Router.class)
            .map(router -> router.uriRoutes()
                .map(route -> route.getUriMatchTemplate().toPathString())
                .filter(path -> isHidden(path, mapping))
                .distinct()
                .toList())
            .orElse(List.of());
    }

    /**
     * @param template The path template of a route, such as {@code /camel/{id}}
     * @param mapping  The mapping of a servlet: a path prefix ({@code /camel/*}), an extension
     *                 ({@code *.do}) or an exact path
     * @return Whether the requests of the route go to the servlet, as far as the literal start of the
     * template tells
     */
    static boolean isHidden(String template, String mapping) {
        int variable = template.indexOf('{');
        String literal = variable < 0 ? template : template.substring(0, variable);
        boolean exact = variable < 0;
        if (mapping.endsWith("/*")) {
            String prefix = mapping.substring(0, mapping.length() - 2);
            return literal.equals(prefix) || literal.startsWith(prefix + '/');
        }
        if (mapping.startsWith("*.")) {
            return exact && literal.endsWith(mapping.substring(1));
        }
        // the default servlet, "/", only receives the requests that no other servlet maps
        return exact && !"/".equals(mapping) && literal.equals(mapping);
    }
}
