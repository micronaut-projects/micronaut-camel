// tag::filter[]
import { HttpMethod, HttpRequest, HttpResponse } from "java:io.micronaut.http";
import { RequestFilter, ServerFilter } from "java:io.micronaut.http.annotation";

@ServerFilter("/books/**") // <1>
export class ApiKeyFilter {

    @RequestFilter
    checkApiKey(request: HttpRequest<any>): HttpResponse<any> | null {
        if (request.getMethod() === HttpMethod.POST && request.getHeaders().get("X-API-Key") !== "s3cr3t") {
            return HttpResponse.unauthorized(); // <2>
        }
        return null; // <3>
    }
}
// end::filter[]
