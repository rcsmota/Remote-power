package com.remotepower

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store = MachineStore(app)
    val machines = mutableStateListOf<Machine>().also { it.addAll(store.load()) }
    val status = mutableStateMapOf<String, Status>()
    val busy = mutableStateMapOf<String, Boolean>()
    val found = mutableStateListOf<Found>()
    var scanning by androidx.compose.runtime.mutableStateOf(false)
        private set
    var subnet by androidx.compose.runtime.mutableStateOf<Subnet?>(null)
        private set
    private var scanJob: Job? = null

    fun startDiscovery() {
        scanJob?.cancel()
        found.clear()
        val sn = Discovery.localSubnet(getApplication())
        subnet = sn
        if (sn == null) { messages.tryEmit("Sem rede IPv4 ativa (ligue-se ao Wi-Fi)"); return }
        scanning = true
        scanJob = viewModelScope.launch {
            try {
                Discovery.scan(sn).collect { f ->
                    found.add(f)
                    found.sortBy { it.ip.split(".").fold(0L) { a, p -> a * 256 + p.toLong() } }
                }
            } finally { scanning = false }
        }
    }

    fun stopDiscovery() { scanJob?.cancel(); scanning = false }

    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    fun refresh() {
        machines.toList().forEach { m ->
            viewModelScope.launch {
                status[m.id] = if (Probe.isUp(m)) Status.ON else Status.OFF
            }
        }
    }

    fun upsert(m: Machine) {
        val i = machines.indexOfFirst { it.id == m.id }
        if (i >= 0) machines[i] = m else machines.add(m)
        store.save(machines)
        refresh()
    }

    fun delete(m: Machine) {
        machines.removeAll { it.id == m.id }
        status.remove(m.id)
        store.save(machines)
    }

    fun wake(m: Machine) = launchAction(m) {
        val detail = Wol.send(m, getApplication())
        messages.tryEmit("WoL enviado a ${m.name} ($detail)")
    }

    fun power(m: Machine, a: PowerAction) = launchAction(m) {
        val r = Ssh.run(m, a)
        if (r.learnedHostKey != null && m.hostKey == null) {
            val i = machines.indexOfFirst { it.id == m.id }
            if (i >= 0) { machines[i] = machines[i].copy(hostKey = r.learnedHostKey); store.save(machines) }
        }
        val verb = if (a == PowerAction.SHUTDOWN) "Desligar" else "Suspender"
        messages.tryEmit(if (r.ok) "$verb: comando enviado a ${m.name}" else "$verb: ${r.message}")
    }

    private fun launchAction(m: Machine, block: suspend () -> Unit) {
        if (busy[m.id] == true) return
        viewModelScope.launch {
            busy[m.id] = true
            try { block() } catch (e: Exception) { messages.tryEmit(e.message ?: "Erro") }
            finally { busy[m.id] = false }
            refresh()
        }
    }
}
