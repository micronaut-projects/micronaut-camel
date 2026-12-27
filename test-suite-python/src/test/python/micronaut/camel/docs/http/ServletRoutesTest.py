from typing import Annotated

from jakarta.inject import Inject
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.apache.camel import CamelContext
from org.apache.camel.component.servlet import ServletEndpoint
from org.junit.jupiter.api import Test


# the routes need a servlet container of Micronaut Servlet to be served, which the Netty server of the test suite
# is not: the servlet module tests the serving, this test the endpoints that the routes consume from
@MicronautTest(environments=["docs-servlet"], startApplication=False)
class ServletRoutesTest:

    camel_context: Annotated[CamelContext, Inject]

    @Test
    def the_routes_and_the_rest_services_consume_from_servlet_endpoints(self) -> None:
        # the consumers of the REST services are servlet endpoints too
        paths = [endpoint.getPath() for endpoint in self.camel_context.getEndpoints() if isinstance(endpoint, ServletEndpoint)]

        assert "/hello" in paths and "/orders" in paths, paths
        assert self.camel_context.getRestConfiguration().getComponent() == "servlet"
