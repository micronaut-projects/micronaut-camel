import { Controller, Get, QueryValue } from "java:io.micronaut.http.annotation";

@Controller("/stock")
export class InventoryController {

    @Get("/{item}")
    stock(item: string, @QueryValue warehouse: string): string {
        return warehouse === "north" && item === "book" ? "12" : "0";
    }
}
