# tag::bean[]
from jakarta.inject import Singleton
from micronaut.core.annotation import ReflectiveAccess


@Singleton
@ReflectiveAccess
class PriceService:

    def priceOf(self, item: str) -> int:
        return len(item) * 10
# end::bean[]
