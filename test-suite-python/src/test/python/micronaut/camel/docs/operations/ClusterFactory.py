# tag::factory[]
from typing import Annotated

from jakarta.inject import Singleton
from micronaut.context.annotation import Factory, Requires, Value
from org.apache.camel.cluster import CamelClusterService
from org.apache.camel.component.file.cluster import FileLockClusterService


# end::factory[]
@Requires(env="docs-cluster")
# tag::factory[]
@Factory
class ClusterFactory:

    @Singleton
    def cluster_service(self, root: Annotated[str, Value("${cluster.root}")]) -> CamelClusterService:  # <1>
        service = FileLockClusterService()
        service.setRoot(root)
        return service
# end::factory[]
