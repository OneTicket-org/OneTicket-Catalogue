package org.oneticket.catalogue.service

import org.oneticket.catalogue.domain.Event
import org.oneticket.catalogue.domain.EventCursor
import org.oneticket.catalogue.domain.EventId
import org.oneticket.catalogue.domain.EventSearch
import org.oneticket.catalogue.domain.VersionedEvent

/** Port of the event store ([SVC-13]); answers in domain types only ([SVC-05]). */
interface EventRepository {
    /** Up to [size] events matching [search], in its order, strictly after [after] when given. */
    fun page(search: EventSearch, after: EventCursor?, size: Int): List<Event>

    /** The event with its venue and their row versions; null when it does not exist. */
    fun find(id: EventId): VersionedEvent?
}
