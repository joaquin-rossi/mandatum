package mandatum;

import java.time.Instant;

// id: its place among all the events of the exchange, to resume after it. Null in the Open events, which are not
// something that happened, as is the time.
// event: null to tell that what was missing has been sent, and what follows is live; its id is where that starts.
public record TraderUpdate(Long id, Instant time, TraderEvent event) {
}
