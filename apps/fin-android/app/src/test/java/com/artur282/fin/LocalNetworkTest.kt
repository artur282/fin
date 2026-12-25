package com.artur282.fin

import com.artur282.fin.domain.LocalNetwork
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkTest {

    @Test
    fun runtimePermissionIsOnlyRequiredFromApi37() {
        assertFalse(LocalNetwork.requiresRuntimePermission(36))
        assertFalse(LocalNetwork.requiresRuntimePermission(35))
        assertTrue(LocalNetwork.requiresRuntimePermission(37))
    }

    @Test
    fun privateLanHostsRequireThePermission() {
        assertTrue(LocalNetwork.requiresLocalNetworkPermission("http://10.0.2.2:8000"))
        assertTrue(LocalNetwork.requiresLocalNetworkPermission("https://192.168.1.10:8443/v1"))
        assertTrue(LocalNetwork.requiresLocalNetworkPermission("http://172.16.0.5"))
        assertTrue(LocalNetwork.requiresLocalNetworkPermission("http://172.31.255.1"))
        assertTrue(LocalNetwork.requiresLocalNetworkPermission("http://169.254.1.2"))
        assertTrue(LocalNetwork.requiresLocalNetworkPermission("http://fin.local:8000"))
        assertTrue(LocalNetwork.requiresLocalNetworkPermission("http://[fe80::1]:8000"))
        assertTrue(LocalNetwork.requiresLocalNetworkPermission("http://[fd00::2]:8000"))
    }

    @Test
    fun loopbackPublicHostsAndGarbageDoNotRequireIt() {
        assertFalse(LocalNetwork.requiresLocalNetworkPermission("http://127.0.0.1:8000"))
        assertFalse(LocalNetwork.requiresLocalNetworkPermission("http://localhost:8000"))
        assertFalse(LocalNetwork.requiresLocalNetworkPermission("http://[::1]:8000"))
        assertFalse(LocalNetwork.requiresLocalNetworkPermission("https://fin.example.com"))
        assertFalse(LocalNetwork.requiresLocalNetworkPermission("http://172.15.0.1"))
        assertFalse(LocalNetwork.requiresLocalNetworkPermission("http://172.32.0.1"))
        assertFalse(LocalNetwork.requiresLocalNetworkPermission("http://8.8.8.8"))
        assertFalse(LocalNetwork.requiresLocalNetworkPermission("http://999.1.1.1"))
        assertFalse(LocalNetwork.requiresLocalNetworkPermission("not a url"))
        assertFalse(LocalNetwork.requiresLocalNetworkPermission(""))
    }
}
