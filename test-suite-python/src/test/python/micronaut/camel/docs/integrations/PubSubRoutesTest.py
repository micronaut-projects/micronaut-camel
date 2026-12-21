from typing import Annotated

from jakarta.inject import Inject
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.apache.camel import CamelContext
from org.apache.camel.component.google.pubsub import GooglePubsubEndpoint
from org.junit.jupiter.api import Test


# the routes are not started (see application-docs-pubsub.yml): the subscription is not consumed, but the endpoint
# that the route consumes from is the one of the project of the application
@MicronautTest(environments=["docs-pubsub"], startApplication=False)
class PubSubRoutesTest:

    camel_context: Annotated[CamelContext, Inject]

    @Test
    def consumes_from_the_subscription_of_the_project_of_the_application(self) -> None:
        endpoint = next(route.getEndpoint() for route in self.camel_context.getRoutes()
                        if isinstance(route.getEndpoint(), GooglePubsubEndpoint))

        assert endpoint.getProjectId() == "docs-project"
        assert endpoint.getDestinationName() == "orders-subscription"
