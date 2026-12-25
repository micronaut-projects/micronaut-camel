import { DocsServices } from "java:io.micronaut.camel.testservices";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { FluentProducerTemplate } from "java:org.apache.camel";
import { AfterAll, Assertions, Test } from "java:org.junit.jupiter.api";
import { RedisTemplate } from "java:org.springframework.data.redis.core";

// the docs-redis environment starts a Redis server and configures Micronaut Redis with it
// (see io.micronaut.camel.testservices.DocsServices)
@MicronautTest({ environments: ["docs-redis"] })
@ExecuteOn(TaskExecutors.BLOCKING)
export class GreetingCacheRoutesTest {

    @Inject
    private readonly producer!: FluentProducerTemplate;

    @Inject
    private readonly redisTemplate!: RedisTemplate<any, any>;

    @AfterAll
    static stopRedis(): void {
        DocsServices.stopRedis();
    }

    @Test
    routesUseTheRedisOfTheApplication(): void {
        this.producer.to("direct:remember-greeting").withHeader("name", "fred").withBody("Hello Fred").send();

        Assertions.assertEquals("Hello Fred",
            this.producer.to("direct:recall-greeting").withHeader("name", "fred").request(String));
        Assertions.assertEquals("Hello Fred", this.redisTemplate.opsForValue().get("greeting:fred"));
    }
}
