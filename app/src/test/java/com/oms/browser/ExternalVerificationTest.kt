package com.oms.browser

import android.content.Context
import com.oms.browser.ipc.ExternalVerification
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class ExternalVerificationTest {
    @Test
    fun expiredPendingAndApprovedGrantsStayUnreadableAfterRestart() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val prefs = app.getSharedPreferences("verification_grants_v1", Context.MODE_PRIVATE)
        for (phase in listOf("AWAITING_SELECTION", "TASK_AVAILABLE")) {
            val id = "ext_expired_$phase"
            val grant = JSONObject().put("taskId", id).put("owner", "mac/session").put("requestId", id)
                .put("until", System.currentTimeMillis() - 1).put("phase", phase).put("materials", true)
            prefs.edit().putString(id, grant.toString()).commit()
            val registry = ExternalVerification(app, app.runtime)
            val req = JSONObject().put("taskId", id).put("verificationOwner", "mac/session")
            val result = registry.rpc(112, req)
            assertEquals("EXPIRED", result.getString("phase"))
            assertFalse(result.has("pages"))
            assertEquals("SCOPE_DENIED", registry.rpc(103, req).getString("code"))
            assertEquals("SCOPE_DENIED", registry.rpc(104, req).getString("code"))
            assertEquals("SCOPE_DENIED", registry.rpc(112, req.put("verificationOwner", "another")).getString("code"))
        }
    }

    @Test
    fun persistedRefusalSurvivesReplayWithoutExposingTabs() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val registry = ExternalVerification(app, app.runtime)
        val req = JSONObject().put("verificationOwner", "mac/session").put("requestId", "retry").put("question", "Compare")
        val id = registry.rpc(111, req).getString("taskId")
        registry.stopSharing(id)
        val restored = ExternalVerification(app, app.runtime)
        val replay = restored.rpc(111, req)
        assertEquals(id, replay.getString("taskId"))
        assertEquals("DECLINED", replay.getString("phase"))
        assertFalse(replay.has("pages"))
        assertEquals("CONFLICT", restored.rpc(111, req.put("target", "CLOUD_PROVIDER")).getString("code"))
    }
}
