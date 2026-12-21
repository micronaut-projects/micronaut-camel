from typing import Annotated

from com.hazelcast.config import Config
from com.hazelcast.core import HazelcastInstance
from jakarta.inject import Inject, Singleton
from micronaut.context.annotation import Factory, Requires
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.apache.camel import ProducerTemplate
from org.apache.camel.component.hazelcast import HazelcastConstants
from org.junit.jupiter.api import Test


@MicronautTest(environments=["docs-hazelcast"], startApplication=False)
class HazelcastRoutesTest:

    producer: Annotated[ProducerTemplate, Inject]
    hazelcast_instance: Annotated[HazelcastInstance, Inject]

    @Test
    def puts_the_body_into_the_map_of_the_micronaut_instance(self) -> None:
        self.producer.sendBodyAndHeader("direct:status", "shipped", HazelcastConstants.OBJECT_ID, "order-1")

        assert self.hazelcast_instance.getMap("orders").get("order-1") == "shipped"


@Factory
@Requires(env="docs-hazelcast")
class HazelcastConfigFactory:

    # a member that joins no other member
    @Singleton
    def hazelcast_config(self) -> Config:
        config = Config()
        config.setClusterName("docs-hazelcast")
        config.setProperty("hazelcast.phone.home.enabled", "false")
        join = config.getNetworkConfig().getJoin()
        join.getMulticastConfig().setEnabled(False)
        join.getAutoDetectionConfig().setEnabled(False)
        join.getTcpIpConfig().setEnabled(False)
        return config
