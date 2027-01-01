// tag::routes[]
import { Singleton } from "java:jakarta.inject";
import { String } from "java:java.lang";
import { Exchange } from "java:org.apache.camel";
import { RouteBuilder } from "java:org.apache.camel.builder";
import { RestBindingMode } from "java:org.apache.camel.model.rest";
import { Book } from "./Book";

@Singleton
export class BookRoutes extends RouteBuilder {

    private readonly books = new Map<string, Book>();

    configure(): void {
        this.restConfiguration().bindingMode(RestBindingMode.json); // <1>

        this.rest("/books")
            .post().type(Book).outType(Book).to("direct:saveBook") // <2>
            .get("/{isbn}").outType(Book).to("direct:findBook"); // <3>

        this.from("direct:saveBook")
            .process(exchange => {
                const book = exchange.getMessage().getBody(Book)!;
                this.books.set(book.isbn, book);
            })
            .setHeader(Exchange.HTTP_RESPONSE_CODE, this.constant(201)); // <4>

        this.from("direct:findBook")
            .process(exchange => {
                const isbn = exchange.getMessage().getHeader("isbn", String)!;
                exchange.getMessage().setBody(this.books.get(isbn));
            });
    }
}
// end::routes[]
