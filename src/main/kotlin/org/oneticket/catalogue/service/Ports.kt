package org.oneticket.catalogue.service

import org.oneticket.catalogue.domain.Event
import org.oneticket.catalogue.domain.EventCursor
import org.oneticket.catalogue.domain.EventSearch

/** Port of the event store ([SVC-13]); answers in domain types only ([SVC-05]). */
interface EventRepository {
    /** Up to [size] events matching [search], in its order, strictly after [after] when given. */
    fun page(search: EventSearch, after: EventCursor?, size: Int): List<Event>
}
