package org.oneticket.catalogue.events

import org.oneticket.catalogue.CatalogueProps
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** Event use cases ([STY-32]); no HTTP concepts here ([SVC-03]). */
@Service
class EventService(private val events: EventRepository, private val props: CatalogueProps) {

    /**
     * One page of the event list: the limit is clamped by configuration ([API-37]); one extra row is
     * read to know whether a next page exists, so the last page has no cursor ([API-38]).
     */
    @Transactional(readOnly = true)
    fun list(search: EventSearch, after: EventCursor?, requestedLimit: Int?): EventPage {
        val limit = props.pagination.served(requestedLimit)
        val rows = events.page(search, after, limit + 1)
        val items = rows.take(limit)
        val next = if (rows.size > limit) EventCursor.after(items.last(), search.sort) else null
        return EventPage(items, next, limit)
    }
}
