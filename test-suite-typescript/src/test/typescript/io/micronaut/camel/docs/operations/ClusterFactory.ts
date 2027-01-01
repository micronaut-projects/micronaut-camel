// tag::factory[]
import { Factory, Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { CamelClusterService } from "java:org.apache.camel.cluster";
import { FileLockClusterService } from "java:org.apache.camel.component.file.cluster";
// end::factory[]
import { Requires } from "java:io.micronaut.context.annotation";

@Requires({ env: "docs-cluster" })
// tag::factory[]

@Factory
export class ClusterFactory {

    @Singleton
    clusterService(@Value("${cluster.root}") root: string): CamelClusterService { // <1>
        const service = new FileLockClusterService();
        service.setRoot(root);
        return service;
    }
}
// end::factory[]
