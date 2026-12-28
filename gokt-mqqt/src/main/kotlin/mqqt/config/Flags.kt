package mqqt.config

import go.flag.ContinueOnError
import go.flag.newFlagSet
import go.io.discard
import mqqt.auth.Authenticator
import mqqt.auth.User

/** What the command line asked for besides the overrides of the options. */
class CommandLine(val options: BrokerOptions, val parityAuth: Boolean)

/**
 * The command-line flags over the options of the DSL (a flag wins): `-p 1883` (the port of every TCP listener),
 * `--http :8080`, `--store data/mqtt.db` (SQLite), `--sys-interval 10s` (0: no `$SYS` topics), `--pprof`, and
 * `--parity-auth` (the auth setup of the parity sessions: user alice / secret, as tools/mochi-ref -auth).
 * A bad flag throws the GoError of package flag, with its message.
 */
fun BrokerOptions.withFlags(args: List<String>): CommandLine {
    val fs = newFlagSet("gokt-mqqt", ContinueOnError)
    fs.setOutput(discard)
    val port = fs.string("p", "", "TCP port of every listener (overrides listen(tcp(..)))")
    val http = fs.string("http", "", "address of the HTTP /stats server")
    val store = fs.string("store", "", "SQLite file of the persistent store")
    val sys = fs.duration("sys-interval", sysInterval, "interval of the \$SYS topics, 0 turns them off")
    val pprofFlag = fs.bool("pprof", false, "serve net/http/pprof on the HTTP server")
    val parityAuth = fs.bool("parity-auth", false, "parity profile: user alice / secret, no anonymous clients")
    fs.parse(args)

    // Package flag returns pointers, seen here as `T?`, and fills them in parse: the `!!` reads through them afterwards.
    val p = port!!
    var o = copy(
        listeners = if (p.isEmpty()) listeners else listeners.map { Listener.Tcp(it.address.substringBeforeLast(':') + ":" + p) },
        httpAddress = http!!.ifEmpty { httpAddress },
        store = store!!.let { if (it.isEmpty()) this.store else StoreOptions(StoreKind.Sqlite(it), this.store.sessionExpiry, this.store.ackAfterCommit) },
        sysInterval = sys!!,
        pprof = pprofFlag!! || pprof,
    )
    if (parityAuth!!) o = o.copy(authenticator = Authenticator(listOf(User("alice", "secret")), allowAnonymous = false))
    return CommandLine(o, parityAuth)
}
