import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { ValidatorFactory } from "java:jakarta.validation";
import { String } from "java:java.lang";
import { CamelContext, FluentProducerTemplate } from "java:org.apache.camel";
import { BeanValidationException, BeanValidatorComponent } from "java:org.apache.camel.component.bean.validator";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Ticket } from "./Ticket";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class TicketRoutesTest {

    @Inject
    private readonly producer!: FluentProducerTemplate;

    @Inject
    private readonly camelContext!: CamelContext;

    @Inject
    private readonly validatorFactory!: ValidatorFactory;

    @Test
    theComponentUsesMicronautValidation(): void {
        const component = this.camelContext.getComponent("bean-validator", BeanValidatorComponent);

        Assertions.assertSame(this.validatorFactory, component.getValidatorFactory());
    }

    @Test
    validTicketsAreOpened(): void {
        Assertions.assertEquals("opened Broken build", this.producer.to("direct:open-ticket")
            .withBody(new Ticket("Broken build", "fred@example.com"))
            .request(String));
    }

    @Test
    invalidTicketsAreRejected(): void {
        const exchange = this.producer.to("direct:open-ticket").withBody(new Ticket(" ", "not an email")).send();

        const e = exchange.getException();
        Assertions.assertTrue(e instanceof BeanValidationException);
        const invalid = [...(e as BeanValidationException).getConstraintViolations()]
            .map(violation => violation.getPropertyPath().toString());
        Assertions.assertEquals("reporter,title", invalid.sort().join());
    }
}
