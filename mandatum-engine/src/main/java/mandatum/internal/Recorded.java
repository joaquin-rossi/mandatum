package mandatum.internal;

import java.time.Instant;

// An event as it is in the history. seq: its place among all of them, whatever the day
record Recorded(long seq, Instant time, BookEvent event) {}
