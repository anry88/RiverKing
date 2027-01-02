package stub

import kotlinx.coroutines.*
import org.slf4j.LoggerFactory
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.Clock
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong

fun main(args: Array<String>) {
    val state = Path.of(System.getenv("STUB_STATE_DIR") ?: "/data/gameplay-stub")
    if (args.contentEquals(arrayOf("--health"))) {
        val heartbeat = state.resolve("heartbeat")
        check(Files.exists(heartbeat) && Files.getLastModifiedTime(heartbeat).toInstant()
            .isAfter(Instant.now().minusSeconds(90))) { "Worker heartbeat is stale" }
        return
    }
    require(args.all { it == "--once" }) { "Options: --once, --health" }
    val pauseSeconds = System.getenv("STUB_ACCOUNT_PAUSE_SECONDS")?.toLong() ?: 0L
    require(pauseSeconds in 0..3_600)
    val scheduleZone = ZoneId.of(System.getenv("STUB_SCHEDULE_TIME_ZONE") ?: "UTC")
    val baseUrl = System.getenv("STUB_SERVER_URL") ?: error("STUB_SERVER_URL is required")
    val uri = java.net.URI(baseUrl)
    require(uri.scheme in listOf("http", "https") && uri.host != null && uri.userInfo == null)
    Files.createDirectories(state)
    val log = LoggerFactory.getLogger("GameplayStub")
    FileChannel.open(state.resolve("worker.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
        val lock = channel.tryLock() ?: error("Another gameplay-stub worker is running")
        lock.use {
            val store = SessionStore(state.resolve("accounts.json"))
            GameServer(baseUrl, store).use { server ->
                try {
                    runBlocking {
                        val workerJob = coroutineContext.job
                        val shutdown = Thread { runBlocking { workerJob.cancelAndJoin() } }
                        Runtime.getRuntime().addShutdownHook(shutdown)
                        try {
                            server.initialize()
                            BotNicknames.synchronize(server, store)
                            val ids = store.accounts().map { it.userId }
                            val schedule = BotSchedule(store.accounts(), Clock.system(scheduleZone))
                            log.info("HTTP client ready accounts=50 server={} accountPauseSeconds={} scheduleTimeZone={} activeAccounts={}",
                                baseUrl, pauseSeconds, scheduleZone, ids.count(schedule::isActive))
                            BotShift.values().forEach { shift ->
                                log.info("Schedule group={} window={} userIds={}", shift, shift.window,
                                    ids.filter { schedule.shift(it) == shift }.joinToString(","))
                            }
                            val recipes = RecipeCache()
                            val forecasts = BaitForecastCache()
                            val noBites = AtomicLong()
                            val completed = AtomicLong()
                            val caught = AtomicLong()
                            val failed = AtomicLong()
                            val heartbeat = launch(Dispatchers.IO) {
                                while (isActive) {
                                    val tmp = state.resolve("heartbeat.tmp")
                                    Files.writeString(tmp, "at=${Instant.now()} accounts=50 activeAccounts=${ids.count(schedule::isActive)} scheduleTimeZone=$scheduleZone cycles=${completed.get()} caught=${caught.get()} noBites=${noBites.get()} errors=${failed.get()}\n")
                                    Files.move(tmp, state.resolve("heartbeat"), StandardCopyOption.REPLACE_EXISTING)
                                    delay(15_000)
                                }
                            }
                            try {
                                runSequentially(ids, once = "--once" in args, pauseMillis = pauseSeconds * 1_000,
                                    canStart = schedule::isActive,
                                    onError = { uid, e -> failed.incrementAndGet(); log.error("Cycle failed userId={}", uid, e) },
                                ) { uid ->
                                    val account = store.get(uid)
                                    log.info("Cycle started userId={} nickname={} language={} group={}", uid, account.nickname, account.language, schedule.shift(uid))
                                    val result = GameCycle(server.forAccount(uid), recipes, forecasts).run()
                                    if (result == GameCycle.Result.NO_BITE) noBites.incrementAndGet()
                                    if (result == GameCycle.Result.CAUGHT) caught.incrementAndGet()
                                    completed.incrementAndGet()
                                    log.info("Cycle complete userId={} result={}", uid, result)
                                }
                            } finally {
                                withContext(NonCancellable) {
                                    heartbeat.cancelAndJoin()
                                    Files.deleteIfExists(state.resolve("heartbeat"))
                                    log.info("Worker stopped cycles={} caught={} noBites={} errors={}", completed.get(), caught.get(), noBites.get(), failed.get())
                                }
                            }
                        } finally {
                            try { Runtime.getRuntime().removeShutdownHook(shutdown) } catch (_: IllegalStateException) { }
                        }
                    }
                } catch (_: CancellationException) {
                    log.info("Worker shutdown requested")
                }
            }
        }
    }
}
