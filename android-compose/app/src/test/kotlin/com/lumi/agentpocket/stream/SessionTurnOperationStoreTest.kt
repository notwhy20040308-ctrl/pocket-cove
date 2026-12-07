package com.lumi.agentpocket

import org.junit.Assert.*
import org.junit.Test

class SessionTurnOperationStoreTest {
    private val key = SessionTurnOperationStore.Key("host-A", "credentials-A", "native:thread", "account-A")

    @Test fun aFreshChatCanReadTheOriginalAttemptWithoutRestoringItsDialogOrWritePermission() {
        val store = SessionTurnOperationStore()
        val operations = store.open(key)
        val old = ChatContinuity(operations)
        val target = object : RemoteTurnTarget {
            override val authorized = setOf(RemoteTurnAction.DELETE)
            override val supported = authorized
        }
        val policy = object : RemoteTurnPolicy {
            override fun target(node: PocketModels.TurnNode) = target
            override fun matches(target: RemoteTurnTarget, history: PocketModels.ConversationMapData) = true
            override fun submit(inspect: ChatInspectActions, request: RemoteTurnRequest, finished: (RemoteTurnReceipt) -> Unit) =
                error("A host receipt must never issue a POST simply by reopening a chat")
        }
        val action = RemoteTurnConfirmation(key.sessionId, RemoteTurnAction.DELETE, policy, target, "message-1", "draft", messageDeliveryId = "")
        action.request = RemoteTurnRequest(key.sessionId, "op-test", action.action, target, null)
        action.receipt = RemoteTurnReceipt(RemoteTurnStatus.QUEUED)
        old.chatPanels.remoteTurnOperations[action.key] = action
        old.chatPanels.remoteTurnConfirmation = action
        old.showHeaderMenu.value = true
        store.leave(key, operations)

        val resumed = ChatContinuity(store.open(key))
        assertNotSame(old, resumed)
        assertNull(resumed.chatPanels.remoteTurnConfirmation)
        assertFalse(resumed.showHeaderMenu.value)
        val same = resumed.chatPanels.remoteTurnOperations[action.key]
        assertSame(action, same)
        assertEquals("op-test", same!!.request!!.operationId)
        assertEquals(RemoteTurnBlock.EXPIRED, same.revoked)
        for (other in listOf(key.copy(hostId = "host-B"), key.copy(credentials = "credentials-B"),
                key.copy(account = "account-B"), key.copy(sessionId = "native:other"))) {
            assertTrue(store.open(other).native.isEmpty())
        }
    }

    @Test fun overlappingCompositionsLeaveAnEmptySessionOnlyAfterTheLastOwnerExits() {
        val store = SessionTurnOperationStore()
        val first = store.open(key)
        val second = store.open(key)
        assertSame(first, second)
        store.leave(key, first)
        val third = store.open(key)
        assertSame(second, third)
        store.leave(key, second)
        store.leave(key, third)
        assertNotSame(first, store.open(key))
    }
}
