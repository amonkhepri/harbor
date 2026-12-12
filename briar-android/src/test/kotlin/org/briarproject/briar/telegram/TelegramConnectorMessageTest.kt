package org.briarproject.briar.telegram

import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.LoadFailed
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.Success
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.telegram.TelegramConnector
import org.briarproject.bramble.api.lifecycle.ServiceException
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicReference

private fun telegramMessage(
	chatId: Long,
	messageId: Long,
	dateSeconds: Int,
	isOutgoing: Boolean,
	text: String,
	type: ConnectorMessageType = ConnectorMessageType.TEXT,
) = ConnectorMessage(
	ConnectorSources.TELEGRAM,
	chatId.toString(),
	messageId.toString(),
	dateSeconds,
	isOutgoing,
	text,
	messageId,
	type,
)

private fun telegramThread(
	chatId: Long,
	title: String,
	latestActivityDateSeconds: Int,
	latestMessageText: String = "",
	isLatestMessageOutgoing: Boolean = false,
	latestMessageType: ConnectorMessageType = ConnectorMessageType.TEXT,
) = ConnectorThread(
	ConnectorSources.TELEGRAM,
	chatId.toString(),
	title,
	latestActivityDateSeconds,
	latestMessageText,
	isLatestMessageOutgoing,
	latestMessageType,
)

class TelegramConnectorMessageTest {
	@get:Rule
	val testFolder = TemporaryFolder()

	@After
	fun tearDown() {
		Client.resetTestState()
	}

	private fun assertSentRequests(vararg requestNames: String) {
		assertEquals(requestNames.toList(), Client.getSentRequestNames())
	}

	private fun FakeTelegramConnector.lastRequestLimits() =
		Triple(lastChatLimit, lastMessageChatId, lastMessageLimit)

	private fun readMessages(
		client: TelegramConnector,
		threadId: String,
		limit: Int,
	): List<ConnectorMessage> =
		(client.getRecentMessageReadResult(threadId, limit) as Success).messages

	@Test
	fun testDisabledConnectorReturnsDisabledEmptyMessageLists() {
		val connector = DisabledTelegramConnector()

		assertEquals(ConnectorSources.TELEGRAM, connector.source)
		assertEquals(listOf(false, false), listOf(connector.isEnabled(), connector.isAuthorized()))
		assertEquals(
			emptyList<ConnectorThread>() to Success(emptyList()),
			connector.getRecentThreads(5) to connector.getRecentMessageReadResult("1", 5),
		)
	}

	@Test
	fun testEnabledConnectorExposesReadOnlyConnectorContract() {
		val connector = FakeTelegramConnector(
			chats = listOf(
				telegramThread(
					10L,
					"synthetic",
					1_700_000_000,
					"preview",
					true,
					ConnectorMessageType.TEXT,
				),
			),
			messages = listOf(
				telegramMessage(
					10L,
					20L,
					1_700_000_001,
					false,
					"body",
				),
			),
		)

		assertEquals(listOf(true, true), listOf(connector.isEnabled(), connector.isAuthorized()))
		assertEquals(
			listOf(
				ConnectorThread(
					ConnectorSources.TELEGRAM,
					"10",
					"synthetic",
					1_700_000_000,
					"preview",
					true,
					ConnectorMessageType.TEXT,
				),
			) to
				ConnectorMessageReadResult.Success(
					listOf(
						ConnectorMessage(
							ConnectorSources.TELEGRAM,
							"10",
							"20",
							1_700_000_001,
							false,
							"body",
							20L,
							ConnectorMessageType.TEXT,
						),
					),
				),
			connector.getRecentThreads(3) to
				connector.getRecentMessageReadResult("10", 2),
		)
		assertEquals(Triple(3, 10L, 2), connector.lastRequestLimits())
	}

	@Test
	fun testReadOnlyConnectorRejectsNonNumericThreadId() {
		val connector = FakeTelegramConnector()

		assertEquals(
			ConnectorMessageReadResult.LoadFailed,
			connector.getRecentMessageReadResult("thread-1", 2),
		)
		assertEquals(Triple(0, 0L, 0), connector.lastRequestLimits())
	}

	@Test
	fun testReadOnlyConnectorPreservesLoadFailureResult() {
		val connector = FakeTelegramConnector(messageReadResult = LoadFailed)

		assertEquals(
			ConnectorMessageReadResult.LoadFailed,
			connector.getRecentMessageReadResult("10", 2),
		)
	}

	@Test
	fun testReflectiveClientMapsRecentChatsAndTextMessages() {
		val client = readyReflectiveMessageClient {
			Client.setChats(
				chat(
					10L,
					lastMessageDateSeconds = 1_700_000_000,
					body = "chat preview",
					isOutgoing = true,
				),
				chat(
					11L,
					lastMessageDateSeconds = 1_700_000_001,
					isOutgoing = true,
					isText = false,
				),
			)
			Client.setMessages(
				10L,
				textMessage(10L, 20L, 1_700_000_001, isOutgoing = false),
				photoMessage(10L, 21L, 1_700_000_002),
			)
		}

		assertEquals(ConnectorSources.TELEGRAM, client.source)
		assertEquals(
			listOf(
				telegramThread(
					10L,
					"",
					1_700_000_000,
					"chat preview",
					true,
				),
				telegramThread(
					11L,
					"",
					1_700_000_001,
					"",
					true,
					ConnectorMessageType.PHOTO,
				),
			) to
				listOf(
					telegramMessage(10L, 20L, 1_700_000_001, false, ""),
					telegramMessage(
						10L,
						21L,
						1_700_000_002,
						false,
						"",
						ConnectorMessageType.PHOTO,
					),
				),
			client.getRecentThreads(3) to readMessages(client, "10", 3),
		)
	}

	@Test
	fun testReflectiveClientPreservesPhotoCaptionsInHistoryAndPreview() {
		val client = readyReflectiveMessageClient {
			Client.setChats(
				chat(
					12L,
					lastMessageDateSeconds = 1_700_000_003,
					body = "caption preview",
					isText = false,
				),
			)
			Client.setMessages(
				12L,
				photoMessage(12L, 30L, 1_700_000_004, caption = "caption history"),
				photoMessage(12L, 31L, 1_700_000_005),
				textMessage(12L, 32L, 1_700_000_006, isOutgoing = false, body = "plain text"),
			)
		}

		assertEquals(
			listOf(
				telegramThread(
					12L,
					"",
					1_700_000_003,
					"caption preview",
					false,
					ConnectorMessageType.PHOTO,
				),
			),
			client.getRecentThreads(1),
		)
		assertEquals(
			listOf(
				telegramMessage(
					12L,
					30L,
					1_700_000_004,
					false,
					"caption history",
					ConnectorMessageType.PHOTO,
				),
				telegramMessage(
					12L,
					31L,
					1_700_000_005,
					false,
					"",
					ConnectorMessageType.PHOTO,
				),
				telegramMessage(12L, 32L, 1_700_000_006, false, "plain text"),
			),
			readMessages(client, "12", 3),
		)
	}

	@Test
	fun testReflectiveClientLoadsPartialChatPagesUntilLimit() {
		val client = readyReflectiveMessageClient {
			Client.setMaxChatLoadPageSize(1)
			Client.setChats(
				chat(10L, lastMessageDateSeconds = 1_700_000_003),
				chat(11L, lastMessageDateSeconds = 1_700_000_002),
				chat(12L, lastMessageDateSeconds = 1_700_000_001),
			)
		}

		assertEquals(listOf("10", "11", "12"), client.getRecentThreads(3).map { it.threadId })
		assertSentRequests(
			"LoadChats",
			"GetChats",
			"LoadChats",
			"GetChats",
			"LoadChats",
			"GetChats",
			"GetChat",
			"GetChat",
			"GetChat",
			"Close",
		)
	}

	@Test
	fun testReflectiveClientReturnsAlreadyLoadedChatsWhenLaterChatPageFails() {
		val client = readyReflectiveMessageClient {
			Client.setMaxChatLoadPageSize(1)
			Client.setChats(
				chat(10L, lastMessageDateSeconds = 1_700_000_002),
				chat(11L, lastMessageDateSeconds = 1_700_000_001),
			)
			Client.setRejectGetChatsAfterPages(1)
		}

		assertEquals(listOf("10"), client.getRecentThreads(3).map { it.threadId })
		assertSentRequests(
			"LoadChats",
			"GetChats",
			"LoadChats",
			"GetChats",
			"GetChat",
			"Close",
		)
	}

	@Test
	fun testReflectiveClientPaginatesPartialHistoryPages() {
		val client = readyReflectiveMessageClient {
			Client.setMaxHistoryPageSize(1)
			Client.setMessages(
				10L,
				textMessage(10L, 40L, 1_700_000_004, isOutgoing = false, body = "latest"),
				textMessage(10L, 30L, 1_700_000_003, isOutgoing = false, body = "middle"),
				textMessage(10L, 20L, 1_700_000_002, isOutgoing = true, body = "older"),
				textMessage(10L, 10L, 1_700_000_001, isOutgoing = false, body = "oldest"),
			)
		}

		val messages = readMessages(client, "10", 4)

		assertEquals(
			listOf(40L, 30L, 20L, 10L) to listOf("latest", "middle", "older", "oldest"),
			messages.map { it.sourceMessageOrder } to messages.map { it.text },
		)
		assertSentRequests(
			"GetChatHistory",
			"GetChatHistory",
			"GetChatHistory",
			"GetChatHistory",
			"Close",
		)
	}

	@Test
	fun testReflectiveClientDistinguishesHistoryErrorFromEmptyConversation() {
		val emptyClient = readyReflectiveMessageClient {
			Client.setMessages(10L)
		}
		assertEquals(
			Success(emptyList()),
			emptyClient.getRecentMessageReadResult("10", 3),
		)

		val failingClient = readyReflectiveMessageClient {
			Client.setMessages(
				10L,
				textMessage(10L, 40L, 1_700_000_004, isOutgoing = false, body = "latest"),
			)
			Client.setRejectGetChatHistory(true)
		}

		assertEquals(LoadFailed, failingClient.getRecentMessageReadResult("10", 3))
	}

	@Test
	fun testReflectiveClientReturnsAlreadyFetchedMessagesWhenLaterHistoryPageFails() {
		val client = readyReflectiveMessageClient {
			Client.setMaxHistoryPageSize(1)
			Client.setMessages(
				10L,
				textMessage(10L, 40L, 1_700_000_004, isOutgoing = false, body = "latest"),
				textMessage(10L, 30L, 1_700_000_003, isOutgoing = false, body = "middle"),
			)
			Client.setRejectGetChatHistoryAfterPages(1)
		}

		val result = client.getRecentMessageReadResult("10", 4)

		assertEquals(listOf(40L), (result as? Success)?.messages?.map { it.sourceMessageOrder })
	}

	@Test
	fun testReflectiveClientUsesDatabaseEncryptionKeyWhenSettingParameters() {
		Client.resetTestState()
		Client.setAuthorizationStateAfterTdlibParameters(TdApi.AuthorizationStateReady())
		val client = configuredReflectiveMessageClient()

		assertEquals(true, client.isAuthorized())
		assertArrayEquals(TDLIB_KEY, Client.getLastDatabaseEncryptionKey())
		assertSentRequests("SetTdlibParameters", "Close")
	}

	@Test
	fun testReflectiveClientStopsBeforeParametersWithoutDatabaseEncryptionKey() {
		Client.resetTestState()
		val tdlibDir = testFolder.newFolder("tdlib-no-key")
		val client = ReflectiveTelegramTdlibMessageClient(
			tdlibDirectory = tdlibDir,
			apiId = 1,
			apiHash = "x",
			requestTimeoutMs = 1_000L,
		)

		assertEquals(
			false to (emptyList<ConnectorThread>() to LoadFailed),
			client.isAuthorized() to
				(client.getRecentThreads(1) to client.getRecentMessageReadResult("10", 1)),
		)
		assertEquals(false, File(tdlibDir, "database").exists())
	}

	@Test
	fun testReflectiveClientSerializesConcurrentReadsForSharedTdlibDirectory() {
		Client.resetTestState()
		Client.setAuthorizationStateAfterTdlibParameters(TdApi.AuthorizationStateReady())
		Client.setAuthorizationUpdateDelaySequenceMs(0L, 1_000L, 0L, 0L)
		Client.setChats(chat(11L, 1_700_000_003, body = "preview"))
		Client.setMessages(
			11L,
			textMessage(11L, 21L, 1_700_000_004, isOutgoing = false, body = "body"),
		)
		Client.prepareSetTdlibParametersAcceptedLatch()
		val client = configuredReflectiveMessageClient(
			tdlibDirectory = testFolder.newFolder("tdlib-concurrent"),
			requestTimeoutMs = 2_000L,
		)
		val chatsResult = arrayOf<List<ConnectorThread>?>(null)
		val chatsThread = Thread {
			chatsResult[0] = client.getRecentThreads(1)
		}

		chatsThread.start()
		assertEquals(true, Client.awaitSetTdlibParametersAccepted(1_000L))
		val messages = readMessages(client, "11", 1)
		chatsThread.join()

		assertEquals(
			listOf(telegramThread(11L, "", 1_700_000_003, "preview", false)),
			chatsResult[0],
		)
		assertEquals(
			listOf(
				telegramMessage(11L, 21L, 1_700_000_004, false, "body"),
			),
			messages,
		)
	}

	@Test
	fun testSharedAccessGateMakesSessionStopWaitForMessageRead() {
		Client.resetTestState()
		Client.setAuthorizationStateAfterTdlibParameters(TdApi.AuthorizationStateReady())
		Client.setAuthorizationUpdateDelaySequenceMs(0L, 1_000L)
		Client.prepareSetTdlibParametersAcceptedLatch()
		val accessGate = TelegramTdlibAccessGate()
		val client = configuredReflectiveMessageClient(
			tdlibDirectory = testFolder.newFolder("tdlib-shared-gate"),
			requestTimeoutMs = 2_000L,
			accessGate = accessGate,
		)
		val session = TelegramAuthSessionImpl(DisabledTelegramTdlibLoginClient(), accessGate)
		val readFinished = CountDownLatch(1)
		val stopFinished = CountDownLatch(1)

		Thread {
			client.getRecentMessageReadResult("11", 1)
			readFinished.countDown()
		}.start()
		assertEquals(true, Client.awaitSetTdlibParametersAccepted(1_000L))
		Thread {
			session.stopService()
			stopFinished.countDown()
		}.start()

		assertEquals(false, stopFinished.await(100L, MILLISECONDS))
		assertEquals(true, readFinished.await(5L, SECONDS))
		assertEquals(true, stopFinished.await(1L, SECONDS))
	}

	@Test
	fun testSessionStopDuringSlowCallChainAbortsPromptly() {
		Client.resetTestState()
		Client.setAuthorizationStateAfterTdlibParameters(TdApi.AuthorizationStateReady())
		val chats = (1L..10L).map { chat(it, 1_700_000_000 + it.toInt()) }.toTypedArray()
		Client.setChats(*chats)
		val accessGate = TelegramTdlibAccessGate()
		val client = configuredReflectiveMessageClient(
			tdlibDirectory = testFolder.newFolder("tdlib-slow-chain"),
			requestTimeoutMs = 10_000L,
			accessGate = accessGate,
		)
		val loginClient = ReflectiveTelegramTdlibLoginClient(
			tdlibDirectory = testFolder.newFolder("tdlib-login-slow-chain"),
			apiId = 1,
			apiHash = "x",
			tdlibKeyProvider = StaticTelegramTdlibDatabaseKeyProvider(TDLIB_KEY),
			authorizationUpdateTimeoutMs = 1_000L,
			shutdownCloseTimeoutMs = 1_000L,
		)
		val session = TelegramAuthSessionImpl(loginClient, accessGate)
		Client.setGetChatResultDelayMs(30_000L)
		val firstGetChatLatch = CountDownLatch(1)
		Client.setOnGetChatRequest {
			firstGetChatLatch.countDown()
		}

		val readFinished = CountDownLatch(1)
		val stopFinished = CountDownLatch(1)
		val readThread = Thread {
			client.getRecentThreads(10)
			readFinished.countDown()
		}
		readThread.start()

		assertTrue(firstGetChatLatch.await(5L, SECONDS))
		val stopThread = Thread {
			session.stopService()
			stopFinished.countDown()
		}
		stopThread.start()

		assertTrue(stopFinished.await(2L, SECONDS))
		assertTrue(readFinished.await(2L, SECONDS))
		val getChatCalls = Client.getSentRequestNames().count { it == "GetChat" }
		assertEquals(1, getChatCalls)
		readThread.join(2_000L)
		stopThread.join(2_000L)
	}

	@Test
	fun testSessionStopDuringSleepResolvesPromptly() {
		Client.resetTestState()
		Client.setAuthorizationStateAfterTdlibParameters(TdApi.AuthorizationStateReady())
		Client.prepareSetTdlibParametersAcceptedLatch()
		val accessGate = TelegramTdlibAccessGate()
		val client = configuredReflectiveMessageClient(
			tdlibDirectory = testFolder.newFolder("tdlib-sleep-prompt"),
			accessGate = accessGate,
		)
		val loginClient = ReflectiveTelegramTdlibLoginClient(
			tdlibDirectory = testFolder.newFolder("tdlib-login-sleep-prompt"),
			apiId = 1,
			apiHash = "x",
			tdlibKeyProvider = StaticTelegramTdlibDatabaseKeyProvider(TDLIB_KEY),
			authorizationUpdateTimeoutMs = 1_000L,
			shutdownCloseTimeoutMs = 1_000L,
		)
		val session = TelegramAuthSessionImpl(loginClient, accessGate)
		val stopFinished = CountDownLatch(1)

		val readThread = Thread {
			client.getRecentThreads(1)
		}
		readThread.start()

		assertTrue(Client.awaitSetTdlibParametersAccepted(1_000L))
		val startTime = System.currentTimeMillis()
		val stopThread = Thread {
			session.stopService()
			stopFinished.countDown()
		}
		stopThread.start()

		assertTrue(stopFinished.await(2L, SECONDS))
		val durationMs = System.currentTimeMillis() - startTime
		assertTrue(
			"Expected stop to finish faster than 3s sleep, took ${durationMs}ms",
			durationMs < 2_500L,
		)
		readThread.join(2_000L)
		stopThread.join(2_000L)
	}

	@Test
	fun testMessageClientInterruptedDuringSleepAbortsPromptly() {
		Client.resetTestState()
		Client.setAuthorizationStateAfterTdlibParameters(TdApi.AuthorizationStateReady())
		Client.prepareSetTdlibParametersAcceptedLatch()
		val accessGate = TelegramTdlibAccessGate()
		val client = configuredReflectiveMessageClient(
			tdlibDirectory = testFolder.newFolder("tdlib-sleep-interrupt"),
			accessGate = accessGate,
		)
		val readFinished = CountDownLatch(1)
		var threads: List<ConnectorThread> = emptyList()
		val readThread = Thread {
			threads = client.getRecentThreads(1)
			readFinished.countDown()
		}
		readThread.start()

		assertTrue(Client.awaitSetTdlibParametersAccepted(1_000L))
		readThread.interrupt()
		assertTrue(readFinished.await(2L, SECONDS))
		readThread.join(2_000L)
		assertTrue(threads.isEmpty())
		assertTrue(readThread.isInterrupted)
	}

	@Test
	fun testMessageClientInterruptedDuringGetChatAbortsPromptly() {
		Client.resetTestState()
		Client.setAuthorizationStateAfterTdlibParameters(TdApi.AuthorizationStateReady())
		Client.setChats(*(1L..3L).map { chat(it, 1_700_000_000 + it.toInt()) }.toTypedArray())
		Client.setGetChatResultDelayMs(2_000L)
		val started = CountDownLatch(1)
		Client.setOnGetChatRequest { started.countDown() }
		val finished = CountDownLatch(1)
		val accessGate = TelegramTdlibAccessGate()
		val client = configuredReflectiveMessageClient(
			tdlibDirectory = testFolder.newFolder("tdlib-chat-interrupt"),
			requestTimeoutMs = 4_000L,
			accessGate = accessGate,
		)
		val thread = Thread {
			client.getRecentThreads(3)
			finished.countDown()
		}
		thread.start()
		assertTrue(started.await(5L, SECONDS))
		thread.interrupt()
		assertTrue(finished.await(2L, SECONDS))
		thread.join(2_000L)
		assertEquals(1, Client.getSentRequestNames().count { it == "GetChat" })
		assertTrue(thread.isInterrupted)
	}

	@Test
	fun testSessionStopDuringPendingAuthorizationStateAbortsPromptly() {
		Client.resetTestState()
		Client.prepareSetTdlibParametersAcceptedLatch()
		val accessGate = TelegramTdlibAccessGate()
		val client = configuredReflectiveMessageClient(
			tdlibDirectory = testFolder.newFolder("tdlib-auth-stall"),
			requestTimeoutMs = 10_000L,
			accessGate = accessGate,
		)
		val loginClient = ReflectiveTelegramTdlibLoginClient(
			tdlibDirectory = testFolder.newFolder("tdlib-login-auth-stall"),
			apiId = 1,
			apiHash = "x",
			tdlibKeyProvider = StaticTelegramTdlibDatabaseKeyProvider(TDLIB_KEY),
			authorizationUpdateTimeoutMs = 1_000L,
			shutdownCloseTimeoutMs = 1_000L,
		)
		val session = TelegramAuthSessionImpl(loginClient, accessGate)
		val readFinished = CountDownLatch(1)
		val stopFinished = CountDownLatch(1)

		val readThread = Thread {
			client.getRecentThreads(1)
			readFinished.countDown()
		}
		readThread.start()

		assertTrue(Client.awaitSetTdlibParametersAccepted(5_000L))
		val stopThread = Thread {
			session.stopService()
			stopFinished.countDown()
		}
		stopThread.start()

		assertTrue(stopFinished.await(2L, SECONDS))
		assertTrue(readFinished.await(2L, SECONDS))
		readThread.join(2_000L)
		stopThread.join(2_000L)
	}

	@Test
	fun testSessionStopDuringSlowCallChainReportsFailureWhenCloseUnconfirmed() {
		Client.resetTestState()
		Client.setAuthorizationStateAfterTdlibParameters(TdApi.AuthorizationStateReady())
		Client.setCloseAuthorizationUpdateEnabled(false)
		val chats = (1L..5L).map { chat(it, 1_700_000_000 + it.toInt()) }.toTypedArray()
		Client.setChats(*chats)
		val accessGate = TelegramTdlibAccessGate()
		val client = configuredReflectiveMessageClient(
			tdlibDirectory = testFolder.newFolder("tdlib-unconfirmed-close"),
			requestTimeoutMs = 10_000L,
			accessGate = accessGate,
		)
		val loginClient = ReflectiveTelegramTdlibLoginClient(
			tdlibDirectory = testFolder.newFolder("tdlib-login-unconfirmed-close"),
			apiId = 1,
			apiHash = "x",
			tdlibKeyProvider = StaticTelegramTdlibDatabaseKeyProvider(TDLIB_KEY),
			authorizationUpdateTimeoutMs = 1_000L,
			shutdownCloseTimeoutMs = 1_000L,
		)
		val session = TelegramAuthSessionImpl(loginClient, accessGate)
		Client.setGetChatResultDelayMs(30_000L)
		val firstGetChatLatch = CountDownLatch(1)
		Client.setOnGetChatRequest {
			firstGetChatLatch.countDown()
		}

		val readFinished = CountDownLatch(1)
		val stopFinished = CountDownLatch(1)
		val stopFailure = AtomicReference<Throwable?>()
		val readThread = Thread {
			client.getRecentThreads(5)
			readFinished.countDown()
		}
		readThread.start()

		try {
			assertTrue(firstGetChatLatch.await(5L, SECONDS))
			val stopThread = Thread {
				try {
					session.stopService()
				} catch (e: Throwable) {
					stopFailure.set(e)
				} finally {
					stopFinished.countDown()
				}
			}
			stopThread.start()

			assertTrue(stopFinished.await(2L, SECONDS))
			assertTrue(readFinished.await(2L, SECONDS))
			readThread.join(2_000L)
			stopThread.join(2_000L)
			assertTrue(
				"Expected stopService() to report failure when the connector's TDLib " +
					"close could not be confirmed, so callers do not proceed as if it is " +
					"safe to delete the account",
				stopFailure.get() is ServiceException,
			)
		} finally {
			Client.setCloseAuthorizationUpdateEnabled(true)
		}
	}

	@Test
	fun testSessionStopSucceedsWhenMessageClientCloseTimedOutDuringOrdinaryReadPriorToStop() {
		Client.resetTestState()
		Client.setAuthorizationStateAfterTdlibParameters(TdApi.AuthorizationStateReady())
		Client.setCloseAuthorizationUpdateEnabled(false)
		val accessGate = TelegramTdlibAccessGate()
		val client = configuredReflectiveMessageClient(
			tdlibDirectory = testFolder.newFolder("tdlib-unconfirmed-close-prior"),
			requestTimeoutMs = 100L,
			accessGate = accessGate,
		)
		val loginClient = ReflectiveTelegramTdlibLoginClient(
			tdlibDirectory = testFolder.newFolder("tdlib-login-unconfirmed-close-prior"),
			apiId = 1,
			apiHash = "x",
			tdlibKeyProvider = StaticTelegramTdlibDatabaseKeyProvider(TDLIB_KEY),
			authorizationUpdateTimeoutMs = 1_000L,
			shutdownCloseTimeoutMs = 1_000L,
			accessGate = accessGate,
		)
		val session = TelegramAuthSessionImpl(loginClient, accessGate)
		try {
			client.getRecentThreads(1)
			assertTrue(
				"A message-client close timeout during an ordinary read (no stop in " +
					"progress) must not poison the access gate for a later, unrelated stop",
				!accessGate.hasUnconfirmedClose(),
			)

			Client.setCloseAuthorizationUpdateEnabled(true)
			session.stopService()
		} finally {
			Client.setCloseAuthorizationUpdateEnabled(true)
		}
	}

	@Test
	fun testSessionStopDuringSlowCallChainReportsFailureWhenReaderInterruptedDuringClose() {
		Client.resetTestState()
		Client.setAuthorizationStateAfterTdlibParameters(TdApi.AuthorizationStateReady())
		Client.setCloseAuthorizationUpdateEnabled(false)
		val chats = (1L..5L).map { chat(it, 1_700_000_000 + it.toInt()) }.toTypedArray()
		Client.setChats(*chats)
		val accessGate = TelegramTdlibAccessGate()
		val client = configuredReflectiveMessageClient(
			tdlibDirectory = testFolder.newFolder("tdlib-unconfirmed-close-interrupted"),
			requestTimeoutMs = 10_000L,
			accessGate = accessGate,
		)
		val loginClient = ReflectiveTelegramTdlibLoginClient(
			tdlibDirectory = testFolder.newFolder("tdlib-login-unconfirmed-close-interrupted"),
			apiId = 1,
			apiHash = "x",
			tdlibKeyProvider = StaticTelegramTdlibDatabaseKeyProvider(TDLIB_KEY),
			authorizationUpdateTimeoutMs = 1_000L,
			shutdownCloseTimeoutMs = 1_000L,
		)
		val session = TelegramAuthSessionImpl(loginClient, accessGate)
		Client.setGetChatResultDelayMs(30_000L)
		val firstGetChatLatch = CountDownLatch(1)
		Client.setOnGetChatRequest {
			firstGetChatLatch.countDown()
		}

		val readFinished = CountDownLatch(1)
		val stopFinished = CountDownLatch(1)
		val stopFailure = AtomicReference<Throwable?>()
		val readThread = Thread {
			client.getRecentThreads(5)
			readFinished.countDown()
		}
		readThread.start()

		try {
			assertTrue(firstGetChatLatch.await(5L, SECONDS))
			val stopThread = Thread {
				try {
					session.stopService()
				} catch (e: Throwable) {
					stopFailure.set(e)
				} finally {
					stopFinished.countDown()
				}
			}
			stopThread.start()

			while (accessGate.isAcceptingCalls()) {
				Thread.sleep(10L)
			}
			readThread.interrupt()

			assertTrue(stopFinished.await(2L, SECONDS))
			assertTrue(readFinished.await(2L, SECONDS))
			readThread.join(2_000L)
			stopThread.join(2_000L)
			assertTrue(readThread.isInterrupted)
			assertTrue(
				"Expected stopService() to report failure when the connector's TDLib " +
					"close confirmation was interrupted, so callers do not proceed as if it is " +
					"safe to delete the account",
				stopFailure.get() is ServiceException,
			)
		} finally {
			Client.setCloseAuthorizationUpdateEnabled(true)
		}
	}

	@Test
	fun testSessionStopDuringSlowLoginOperationAbortsPromptly() {
		Client.resetTestState()
		Client.setAuthorizationStateAfterTdlibParameters(TdApi.AuthorizationStateWaitPhoneNumber())
		val gate = TelegramTdlibAccessGate()
		val loginClient = ReflectiveTelegramTdlibLoginClient(
			tdlibDirectory = testFolder.newFolder("tdlib-login-slow-op"),
			apiId = 1,
			apiHash = "x",
			tdlibKeyProvider = StaticTelegramTdlibDatabaseKeyProvider(TDLIB_KEY),
			authorizationUpdateTimeoutMs = 4_000L,
			shutdownCloseTimeoutMs = 1_000L,
			accessGate = gate,
		)
		val session = TelegramAuthSessionImpl(loginClient, gate)
		session.start()
		Client.setPhoneNumberResultDelayMs(30_000L)
		val authDone = CountDownLatch(1)
		Thread {
			session.submitIdentifier("test-identifier")
			authDone.countDown()
		}.start()

		val deadline = System.nanoTime() + SECONDS.toNanos(2)
		while (!Client.getSentRequestNames().contains("SetAuthenticationPhoneNumber") &&
			System.nanoTime() < deadline
		) {
			Thread.sleep(5L)
		}
		assertTrue(Client.getSentRequestNames().contains("SetAuthenticationPhoneNumber"))

		val stopped = CountDownLatch(1)
		val start = System.nanoTime()
		Thread {
			try {
				session.stopService()
			} finally {
				stopped.countDown()
			}
		}.start()

		assertTrue("stop completed within 1s", stopped.await(1L, SECONDS))
		val stopDurationMs = MILLISECONDS.convert(
			System.nanoTime() - start,
			java.util.concurrent.TimeUnit.NANOSECONDS,
		)
		assertTrue("stop duration under 1000ms: ${stopDurationMs}ms", stopDurationMs < 1000L)
		assertTrue(authDone.await(1L, SECONDS))
	}

	@Test
	fun testSessionStopDuringSlowLoginOperationReportsFailureWhenCloseUnconfirmed() {
		Client.resetTestState()
		Client.setAuthorizationStateAfterTdlibParameters(TdApi.AuthorizationStateWaitPhoneNumber())
		Client.setCloseAuthorizationUpdateEnabled(false)
		val gate = TelegramTdlibAccessGate()
		val loginClient = ReflectiveTelegramTdlibLoginClient(
			tdlibDirectory = testFolder.newFolder("tdlib-login-unconfirmed-close"),
			apiId = 1,
			apiHash = "x",
			tdlibKeyProvider = StaticTelegramTdlibDatabaseKeyProvider(TDLIB_KEY),
			authorizationUpdateTimeoutMs = 4_000L,
			shutdownCloseTimeoutMs = 1_000L,
			accessGate = gate,
		)
		val session = TelegramAuthSessionImpl(loginClient, gate)
		session.start()
		Client.setPhoneNumberResultDelayMs(30_000L)
		val authDone = CountDownLatch(1)
		Thread {
			session.submitIdentifier("test-identifier")
			authDone.countDown()
		}.start()

		val deadline = System.nanoTime() + SECONDS.toNanos(2)
		while (!Client.getSentRequestNames().contains("SetAuthenticationPhoneNumber") &&
			System.nanoTime() < deadline
		) {
			Thread.sleep(5L)
		}
		assertTrue(Client.getSentRequestNames().contains("SetAuthenticationPhoneNumber"))

		val stopped = CountDownLatch(1)
		val stopFailure = AtomicReference<Throwable?>()
		Thread {
			try {
				session.stopService()
			} catch (t: Throwable) {
				stopFailure.set(t)
			} finally {
				stopped.countDown()
			}
		}.start()

		try {
			assertTrue("stop finished within 2s", stopped.await(2L, SECONDS))
			assertTrue(authDone.await(2L, SECONDS))
			assertTrue(
				"Expected stopService() to report failure when login TDLib close was unconfirmed",
				stopFailure.get() is ServiceException,
			)
		} finally {
			Client.setCloseAuthorizationUpdateEnabled(true)
		}
	}

	@Test
	fun testSessionStopDuringOrdinaryCloseWaitAbortsPromptlyAndReportsFailure() {
		Client.resetTestState()
		Client.setCloseAuthorizationUpdateEnabled(false)
		val gate = TelegramTdlibAccessGate()
		val loginClient = ReflectiveTelegramTdlibLoginClient(
			tdlibDirectory = testFolder.newFolder("tdlib-login-ordinary-close-stop"),
			apiId = 1,
			apiHash = "x",
			tdlibKeyProvider = StaticTelegramTdlibDatabaseKeyProvider(TDLIB_KEY),
			authorizationUpdateTimeoutMs = 10_000L,
			shutdownCloseTimeoutMs = 1_000L,
			accessGate = gate,
		)
		val session = TelegramAuthSessionImpl(loginClient, gate)
		session.start()

		val ordinaryCloseDone = CountDownLatch(1)
		val ordinaryCloseThread = Thread {
			session.close()
			ordinaryCloseDone.countDown()
		}
		ordinaryCloseThread.start()

		val deadline = System.nanoTime() + SECONDS.toNanos(2)
		while (!Client.getSentRequestNames().contains("Close") && System.nanoTime() < deadline) {
			Thread.sleep(5L)
		}
		assertTrue(Client.getSentRequestNames().contains("Close"))

		val stopped = CountDownLatch(1)
		val stopFailure = AtomicReference<Throwable?>()
		val startStop = System.nanoTime()
		val stopThread = Thread {
			try {
				session.stopService()
			} catch (t: Throwable) {
				stopFailure.set(t)
			} finally {
				stopped.countDown()
			}
		}
		stopThread.start()

		try {
			assertTrue("stop finished within 2s", stopped.await(2L, SECONDS))
			val stopDurationMs = MILLISECONDS.convert(
				System.nanoTime() - startStop,
				java.util.concurrent.TimeUnit.NANOSECONDS,
			)
			assertTrue("stop duration under 1500ms: ${stopDurationMs}ms", stopDurationMs < 1500L)
			assertTrue("ordinary close finished within 2s", ordinaryCloseDone.await(2L, SECONDS))
			assertTrue(
				"Expected stopService() to report failure when login TDLib close was unconfirmed",
				stopFailure.get() is ServiceException,
			)
		} finally {
			Client.setCloseAuthorizationUpdateEnabled(true)
			ordinaryCloseThread.join(2_000L)
			stopThread.join(2_000L)
		}
	}

	private fun readyReflectiveMessageClient(
		configureClientState: () -> Unit = {},
	): ReflectiveTelegramTdlibMessageClient {
		Client.resetTestState()
		Client.setInitialAuthorizationState(TdApi.AuthorizationStateReady())
		configureClientState()
		return ReflectiveTelegramTdlibMessageClient(requestTimeoutMs = 1_000L)
	}

	private fun configuredReflectiveMessageClient(
		tdlibDirectory: File = testFolder.newFolder("tdlib"),
		requestTimeoutMs: Long = 1_000L,
		accessGate: TelegramTdlibAccessGate = TelegramTdlibAccessGate(),
	) = ReflectiveTelegramTdlibMessageClient(
		tdlibDirectory = tdlibDirectory,
		apiId = 1,
		apiHash = "x",
		tdlibKeyProvider = StaticTelegramTdlibDatabaseKeyProvider(TDLIB_KEY),
		requestTimeoutMs = requestTimeoutMs,
		accessGate = accessGate,
	)

	private class FakeTelegramConnector(
		val authorized: Boolean = true,
		val chats: List<ConnectorThread> = listOf(telegramThread(10L, "", 1_700_000_000)),
		val messages: List<ConnectorMessage> = listOf(
			telegramMessage(10L, 20L, 1_700_000_001, false, ""),
		),
		val messageReadResult: ConnectorMessageReadResult? = null,
	) : TelegramConnector {
		var lastChatLimit = 0
		var lastMessageChatId = 0L
		var lastMessageLimit = 0

		override val source = ConnectorSources.TELEGRAM

		override fun isEnabled(): Boolean = true

		override fun isAuthorized(): Boolean = authorized

		override fun getRecentThreads(limit: Int): List<ConnectorThread> {
			lastChatLimit = limit
			return chats
		}

		override fun getRecentMessageReadResult(
			threadId: String,
			limit: Int,
		): ConnectorMessageReadResult {
			val chatId = threadId.toLongOrNull() ?: return LoadFailed
			lastMessageChatId = chatId
			lastMessageLimit = limit
			return messageReadResult ?: Success(messages)
		}
	}

	private fun chat(
		id: Long,
		lastMessageDateSeconds: Int,
		body: String = "",
		isOutgoing: Boolean = false,
		isText: Boolean = true,
	): TdApi.Chat = TdApi.Chat().also {
		it.id = id
		it.title = ""
		it.lastMessage =
			if (isText) {
				textMessage(id, id * 10, lastMessageDateSeconds, isOutgoing, body)
			} else {
				photoMessage(id, id * 10, lastMessageDateSeconds, caption = body.ifEmpty { null })
					.also { message -> message.isOutgoing = isOutgoing }
			}
	}

	private fun textMessage(
		chatId: Long,
		messageId: Long,
		dateSeconds: Int,
		isOutgoing: Boolean,
		body: String = "",
	): TdApi.Message = TdApi.Message().also {
		it.chatId = chatId
		it.id = messageId
		it.date = dateSeconds
		it.isOutgoing = isOutgoing
		it.content = TdApi.MessageText().also { content ->
			content.text = TdApi.FormattedText().also { text ->
				text.text = body
			}
		}
	}

	private fun photoMessage(
		chatId: Long,
		messageId: Long,
		dateSeconds: Int,
		caption: String? = null,
	): TdApi.Message = TdApi.Message().also {
		it.chatId = chatId
		it.id = messageId
		it.date = dateSeconds
		it.content = TdApi.MessagePhoto().also { content ->
			content.caption = caption?.let { value ->
				TdApi.FormattedText().also { text -> text.text = value }
			}
		}
	}

	private companion object {
		private val TDLIB_KEY = ByteArray(32) { (it + 2).toByte() }
	}
}
