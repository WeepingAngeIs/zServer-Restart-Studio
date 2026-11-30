package dev.anya.restartstudio.core;

import java.io.IOException;

public interface SchedulerStore {
    /** Null means the state file has never existed, not that an existing file was invalid. */
    PersistentState load() throws IOException;
    void save(PersistentState state) throws IOException;
}
