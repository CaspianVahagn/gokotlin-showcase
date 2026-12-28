package mqqt.broker

import mqqt.config.StoreKind
import mqqt.store.MemoryStore
import mqqt.store.Store
import mqqt.store.openSqliteStore

/** The store of `store(memory())` / `store(sqlite(path))`. */
fun openStore(kind: StoreKind): Store = when (kind) {
    StoreKind.Memory -> MemoryStore()
    is StoreKind.Sqlite -> openSqliteStore(kind.path)
}
