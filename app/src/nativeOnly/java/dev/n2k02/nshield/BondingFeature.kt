package dev.n2k02.nshield

import android.content.Context
import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The ordinary NShield APK remains completely VPN-free. */
internal object BondingFeature {
    const val available=false
    val running:StateFlow<Boolean> = MutableStateFlow(false)
    suspend fun stopAndAwait(context:Context)=true
    @Composable fun Page(excluded:Set<String>,busy:Boolean){}
}
