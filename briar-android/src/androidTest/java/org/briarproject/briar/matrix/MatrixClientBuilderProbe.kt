package org.briarproject.briar.matrix

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.startCoroutine
import org.junit.Test
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.ClientSessionDelegate
import org.matrix.rustcomponents.sdk.Session
import org.matrix.rustcomponents.sdk.SqliteStoreBuilder
import java.io.File
import java.security.SecureRandom
import kotlin.system.measureTimeMillis

/** MX-071a diagnostic probe (androidTest only, not product code). */
class MatrixClientBuilderProbe {

	private val tag = "MX071A"
	private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
	private val args get() = InstrumentationRegistry.getArguments()
	private val homeserver get() = args.getString("hs") ?: "http://10.0.2.2:8008"

	private fun freshDir(name: String): File =
		File(ctx.filesDir, "mx071a-$name-${System.nanoTime()}").apply { mkdirs() }

	private fun key(): String {
		val b = ByteArray(32)
		SecureRandom().nextBytes(b)
		return b.joinToString("") { "%02x".format(it) }
	}

	private class MemDelegate : ClientSessionDelegate {
		@Volatile var saved: Session? = null
		override fun saveSessionInKeychain(session: Session) {
			Log.i("MX071A", "delegate.save called")
			saved = session
		}

		override fun retrieveSessionFromKeychain(userId: String): Session {
			Log.i("MX071A", "delegate.retrieve called")
			return saved ?: throw IllegalStateException("no session")
		}
	}

	private fun builder(dir: File, withDelegate: Boolean, withStore: Boolean = true): ClientBuilder {
		var b = ClientBuilder().homeserverUrl(homeserver)
		if (withStore) {
			val data = File(dir, "data").apply { mkdirs() }.absolutePath
			val cache = File(dir, "cache").apply { mkdirs() }.absolutePath
			b = b.sqliteStore(SqliteStoreBuilder(data, cache).passphrase(key()))
		}
		if (withDelegate) b = b.setSessionDelegate(MemDelegate())
		return b
	}

	private fun report(label: String, block: () -> Unit) {
		Log.i(tag, "$label START thread=${Thread.currentThread().name}")
		var result = "OK"
		var cls = ""
		val ms = measureTimeMillis {
			try {
				block()
			} catch (t: Throwable) {
				result = "FAIL"
				cls = t.javaClass.name + ": " + (t.message ?: "").take(120)
			}
		}
		Log.i(tag, "$label RESULT=$result ms=$ms exc=$cls")
	}

	/** Runs [block] as a structured coroutine (real Job + dispatcher) without runBlocking. */
	private fun structured(ctx: CoroutineContext, timeoutMs: Long, block: suspend () -> Unit) {
		val latch = CountDownLatch(1)
		var failure: Throwable? = null
		val job = Job()
		block.startCoroutine(Continuation(ctx + job) { r ->
			failure = r.exceptionOrNull()
			latch.countDown()
		})
		if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
			job.cancel()
			throw IllegalStateException("TIMEOUT after ${timeoutMs}ms")
		}
		failure?.let { throw it }
	}

	private fun maybeLogin(client: Client, label: String) {
		val user = args.getString("user") ?: return
		val pass = args.getString("pass") ?: return
		structured(Dispatchers.IO, 60_000) { client.login(user, pass, "Harbor", null) }
		Log.i(tag, "$label login OK")
	}

	/** A: structured caller, sqlite store + session delegate, runBlocking (real Job). */
	@Test
	fun a_structuredRunBlocking() = report("A.structured.runBlocking.store+delegate") {
		structured(Dispatchers.Default, 60_000) {
			val c = builder(freshDir("a"), withDelegate = true).build()
			Log.i(tag, "A built")
			maybeLogin(c, "A")
		}
	}

	/** B: structured, Dispatchers.IO. */
	@Test
	fun b_structuredIo() = report("B.structured.IO.store+delegate") {
		structured(Dispatchers.Default, 60_000) {
			withContext(Dispatchers.IO) {
				builder(freshDir("b"), withDelegate = true).build()
				Log.i(tag, "B built")
			}
		}
	}

	/** C: structured, sqlite store only (no delegate). */
	@Test
	fun c_structuredStoreOnly() = report("C.structured.store-only") {
		structured(Dispatchers.Default, 60_000) {
			builder(freshDir("c"), withDelegate = false).build()
			Log.i(tag, "C built")
		}
	}

	/** D: structured, delegate only (in-memory store). */
	@Test
	fun d_structuredDelegateOnly() = report("D.structured.delegate-only") {
		structured(Dispatchers.Default, 60_000) {
			builder(freshDir("d"), withDelegate = true, withStore = false).build()
			Log.i(tag, "D built")
		}
	}

	/** Latch-based direct call of the suspend build(), [ctx] as the continuation context. */
	private fun latchBuild(label: String, ctx: CoroutineContext, withDelegate: Boolean) =
		report(label) {
			val b = builder(freshDir(label.take(1).lowercase()), withDelegate)
			val latch = CountDownLatch(1)
			var res: Result<Any?>? = null
			val cont = object : Continuation<Any?> {
				override val context = ctx
				override fun resumeWith(result: Result<Any?>) {
					res = result
					latch.countDown()
				}
			}
			val m = ClientBuilder::class.java.getMethod("build", Continuation::class.java)
			val r = m.invoke(b, cont)
			Log.i(tag, "$label invoke returned suspended=${r === kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED}")
			if (r === kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED &&
				!latch.await(20, TimeUnit.SECONDS)
			) throw IllegalStateException("TIMEOUT 20s")
			res?.getOrThrow()
		}

	@Test
	fun f_latchEmptyCtxMemDelegate() = latchBuild("F.latch.empty.memdelegate", kotlin.coroutines.EmptyCoroutineContext, true)

	@Test
	fun g_latchJobCtxMemDelegate() = latchBuild("G.latch.job.memdelegate", Job(), true)

	@Test
	fun h_latchDefaultDispatcherMemDelegate() =
		latchBuild("H.latch.job+default.memdelegate", Job() + Dispatchers.Default, true)

	@Test
	fun i_latchEmptyCtxNoDelegate() = latchBuild("I.latch.empty.nodelegate", kotlin.coroutines.EmptyCoroutineContext, false)

	/** E: Harbor production path: latch + EmptyCoroutineContext (35s). */
	@Test
	fun e_harborLatchPath() = report("E.harbor.latch.login") {
		val dir = freshDir("e")
		val cfg = MatrixStoreConfiguration(dir, "probe", ByteArray(32).also { SecureRandom().nextBytes(it) })
		val client = ReflectiveMatrixHomeserverDiscoveryClient(
			discoveryTimeoutMs = 35_000L,
			sessionDelegateFactory = DirectMatrixClientSessionDelegateFactory(),
		)
		val user = args.getString("user") ?: "nobody"
		val pass = args.getString("pass") ?: "nothing"
		val detail = client.login(homeserver, user, pass, cfg)
		Log.i(tag, "E login detail=$detail")
	}
}
